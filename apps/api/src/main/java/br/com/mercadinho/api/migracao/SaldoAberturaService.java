package br.com.mercadinho.api.migracao;

import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.financeiro.ContaPagarService;
import br.com.mercadinho.api.financeiro.ContaReceberService;
import br.com.mercadinho.api.migracao.PlanilhaAbertura.Linha;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Migração e reconciliação dos saldos financeiros de abertura (MIG-02): fiado antigo por cliente, contas a pagar por
 * fornecedor e créditos com fornecedor, com data de corte e origem registradas.
 *
 * <p>A simulação aplica as mesmas regras da importação, sem gravar nada, e concilia o total por loja, por pessoa e
 * por vencimento. A importação cria o título em aberto como saldo de abertura (conta a receber de fiado sem venda,
 * conta a pagar de origem ABERTURA): nunca é venda, compra recebida nem despesa do período, então não vira receita
 * nem despesa; só a baixa futura é recebimento ou pagamento. A mesma linha (tipo, pessoa, vencimento e referência)
 * nunca gera dois títulos, nem em reenvio, nem em outra planilha, nem sob requisições simultâneas. Dívida sem cliente
 * ou fornecedor vinculado, valor divergente e linha já importada com outro valor ficam segregadas para revisão.
 */
@Service
public class SaldoAberturaService {

    public static final String RECEBER_FIADO = "RECEBER_FIADO";
    public static final String PAGAR = "PAGAR";
    public static final String CREDITO_FORNECEDOR = "CREDITO_FORNECEDOR";

    public static final String IMPORTADO = "IMPORTADO";
    public static final String REGISTRADO = "REGISTRADO";
    public static final String EXISTENTE = "EXISTENTE";
    public static final String SEGREGADO = "SEGREGADO";
    public static final String ERRO = "ERRO";

    /** Gravidade ERRO descarta a linha; SEGREGAR a registra para revisão sem criar título; AVISO só informa. */
    public record Problema(String gravidade, String codigo, String mensagem) {
    }

    public record Controles(BigDecimal receber, BigDecimal pagar, BigDecimal credito) {
    }

    public record LinhaAnalise(int linha, String tipo, String pessoa, String documento, String referencia,
                               LocalDate vencimento, BigDecimal valorOriginal, BigDecimal valorBaixado,
                               BigDecimal saldo, String situacao, List<Problema> problemas) {
    }

    public record TotalTipo(String tipo, int linhas, BigDecimal saldoOrigem, BigDecimal saldoImportado,
                            BigDecimal saldoExistente, BigDecimal saldoRegistrado, BigDecimal saldoSegregado,
                            BigDecimal controle, BigDecimal diferencaControle, BigDecimal saldoNoFinanceiro,
                            BigDecimal diferencaFinanceiro) {
    }

    public record TotalPessoa(String tipo, String pessoa, String documento, int linhas, BigDecimal saldoOrigem,
                              BigDecimal saldoImportado, BigDecimal saldoSegregado) {
    }

    public record TotalVencimento(String tipo, LocalDate vencimento, int linhas, BigDecimal saldoOrigem,
                                  BigDecimal saldoImportado, BigDecimal saldoSegregado) {
    }

    /** `divergencias` são totais que não fecham; `pendencias` são itens a resolver (segregados, erros, sem controle). */
    public record Conciliacao(boolean conciliado, List<TotalTipo> totais, List<TotalPessoa> porPessoa,
                              List<TotalVencimento> porVencimento, List<String> divergencias, List<String> pendencias) {
    }

    public record Analise(LocalDate dataCorte, int totalLinhas, int importaveis, int registrados, int existentes,
                          int segregados, int comErro, List<LinhaAnalise> linhas, Conciliacao conciliacao) {
    }

    public record ItemCarga(UUID id, int linha, String tipo, String pessoaDocumento, String pessoaNome, UUID clienteId,
                            UUID fornecedorId, String documentoRef, LocalDate vencimento, BigDecimal valorOriginal,
                            BigDecimal valorBaixado, BigDecimal saldo, String situacao, String codigo, String mensagem,
                            UUID contaId) {
    }

    public record Carga(UUID id, String chaveCarga, String arquivoNome, String origemDados, LocalDate dataCorte,
                        UUID operadorId, int totalLinhas, int importados, int registrados, int existentes,
                        int segregados, int linhasComErro, OffsetDateTime criadoEm, List<ItemCarga> itens,
                        Conciliacao conciliacao) {
    }

    /** `repetido` é verdadeiro quando a chave, ou o mesmo conteúdo, já tinha uma carga confirmada. */
    public record ResultadoCarga(Carga carga, boolean repetido) {
    }

    private record CargaLinha(UUID id, String chaveCarga, String impressao, String arquivoNome, String origemDados,
                              LocalDate dataCorte, BigDecimal controleReceber, BigDecimal controlePagar,
                              BigDecimal controleCredito, UUID operadorId, int totalLinhas, int importados,
                              int registrados, int existentes, int segregados, int linhasComErro,
                              OffsetDateTime criadoEm) {
    }

    private record ClienteLinha(UUID id, String nome, String documento, boolean ativo) {
    }

    private record FornecedorLinha(UUID id, String nome, String documento, boolean ativo) {
    }

    private record ExistenteLinha(String chaveNatural, String situacao, BigDecimal valorOriginal,
                                  BigDecimal valorBaixado, BigDecimal saldo) {
    }

    /** O que a conciliação precisa de cada linha válida, venha da análise ou do banco. */
    private record Ponto(String tipo, String pessoaChave, String pessoa, String documento, LocalDate vencimento,
                         BigDecimal saldo, String situacao) {
    }

    private static final class Item {
        final Linha bruta;
        String tipo;
        String documento = "";
        String pessoa = "";
        String referencia = "";
        LocalDate vencimento;
        BigDecimal original;
        BigDecimal baixado;
        BigDecimal saldo;
        String chave;
        String pessoaChave = "";
        UUID clienteId;
        UUID fornecedorId;
        String situacao;
        final List<Problema> problemas = new ArrayList<>();

        Item(Linha bruta) {
            this.bruta = bruta;
        }

        boolean comErro() {
            return problemas.stream().anyMatch(p -> p.gravidade().equals("ERRO"));
        }

        boolean segregar() {
            return problemas.stream().anyMatch(p -> p.gravidade().equals("SEGREGAR"));
        }

        void erro(String codigo, String mensagem) {
            problemas.add(new Problema("ERRO", codigo, mensagem));
        }

        void segregar(String codigo, String mensagem) {
            problemas.add(new Problema("SEGREGAR", codigo, mensagem));
        }

        void aviso(String codigo, String mensagem) {
            problemas.add(new Problema("AVISO", codigo, mensagem));
        }

        Problema principal() {
            return problemas.stream().filter(p -> p.gravidade().equals(comErro() ? "ERRO" : "SEGREGAR")).findFirst()
                    .orElse(null);
        }
    }

    private static final BigDecimal MAX_VALOR = new BigDecimal("99999999999.99");
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);
    private static final Map<String, String> TIPOS = Map.ofEntries(
            Map.entry("FIADO", RECEBER_FIADO), Map.entry("RECEBER", RECEBER_FIADO), Map.entry("ARECEBER", RECEBER_FIADO),
            Map.entry("RECEBERFIADO", RECEBER_FIADO), Map.entry("CADERNETA", RECEBER_FIADO),
            Map.entry("PAGAR", PAGAR), Map.entry("APAGAR", PAGAR), Map.entry("CONTAPAGAR", PAGAR),
            Map.entry("CREDITO", CREDITO_FORNECEDOR), Map.entry("CREDITOFORNECEDOR", CREDITO_FORNECEDOR));
    private static final List<String> ORDEM_TIPOS = List.of(RECEBER_FIADO, PAGAR, CREDITO_FORNECEDOR);

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final ContaReceberService contasReceber;
    private final ContaPagarService contasPagar;
    private final ZoneId fuso;

    public SaldoAberturaService(JdbcClient jdbc, AuditoriaService auditoria, ContaReceberService contasReceber,
                                ContaPagarService contasPagar,
                                @Value("${mercadinho.relatorio.fuso:America/Sao_Paulo}") String fuso) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.contasReceber = contasReceber;
        this.contasPagar = contasPagar;
        this.fuso = ZoneId.of(fuso);
    }

    // ---------- simulação ----------

    /** Mostra, linha a linha, o que a importação faria e concilia os totais, sem gravar nada. */
    @Transactional(readOnly = true)
    public Analise simular(UUID lojaId, LocalDate dataCorte, String csv, Map<String, String> mapeamento,
                           Controles controles) {
        validarCorte(dataCorte);
        Controles c = normalizar(controles);
        List<Item> itens = analisar(lojaId, PlanilhaAbertura.ler(csv, mapeamento), false);
        return resumir(dataCorte, itens, c);
    }

    // ---------- importação ----------

    @Transactional
    public ResultadoCarga importar(SessaoUsuario ator, String chave, String arquivoNome, String origemDados,
                                   LocalDate dataCorte, String csv, Map<String, String> mapeamento,
                                   Controles controles) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave == null ? "" : chave.trim();
        if (chaveNorm.isEmpty() || chaveNorm.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave da carga (até 80 caracteres), gerada uma vez por planilha.");
        }
        validarCorte(dataCorte);
        String origem = origemDados == null ? "" : origemDados.trim();
        if (origem.length() < 3 || origem.length() > 120) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ORIGEM_OBRIGATORIA",
                    "Informe a origem dos dados (sistema ou caderneta anterior), de 3 a 120 caracteres.");
        }
        String arquivo = arquivoNome == null || arquivoNome.isBlank() ? null : truncar(arquivoNome.trim(), 120);
        Controles c = normalizar(controles);
        List<Linha> linhas = PlanilhaAbertura.ler(csv, mapeamento);
        String impressao = impressao(dataCorte, origem, c, linhas);

        // Uma carga por vez na loja: duas planilhas simultâneas não disputam título, cliente nem fornecedor.
        jdbc.sql("select 1 from pg_advisory_xact_lock(hashtextextended(:k, 0))").param("k", "saldo-abertura:" + lojaId)
                .query(Integer.class).single();

        CargaLinha anterior = jdbc.sql(SELECIONAR_CARGA + " where loja_id = :l and chave_carga = :c")
                .param("l", lojaId).param("c", chaveNorm).query(CargaLinha.class).optional().orElse(null);
        if (anterior != null) {
            if (!anterior.impressao().equals(impressao)) {
                throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                        "Esta chave de carga já foi usada com outra planilha ou outros dados de corte.");
            }
            return new ResultadoCarga(montar(lojaId, anterior), true);
        }
        CargaLinha mesmoConteudo = jdbc.sql(SELECIONAR_CARGA + " where loja_id = :l and impressao = :i")
                .param("l", lojaId).param("i", impressao).query(CargaLinha.class).optional().orElse(null);
        if (mesmoConteudo != null) {
            return new ResultadoCarga(montar(lojaId, mesmoConteudo), true);
        }

        List<Item> itens = analisar(lojaId, linhas, true);
        Analise resumo = resumir(dataCorte, itens, c);
        // O total do relatório de origem precisa fechar com a soma das linhas lidas: senão nada é importado.
        List<String> diferencas = resumo.conciliacao().divergencias();
        if (!diferencas.isEmpty()) {
            throw new NegocioException(HttpStatus.UNPROCESSABLE_ENTITY, "TOTAL_CONTROLE_DIVERGE",
                    "O total informado não fecha com a planilha: " + String.join(" ", diferencas)
                            + " Corrija as linhas com erro ou o total de controle e simule de novo.");
        }

        UUID cargaId = UUID.randomUUID();
        jdbc.sql("""
                insert into abertura_carga (id, loja_id, chave_carga, impressao, arquivo_nome, origem_dados, data_corte,
                                            controle_receber, controle_pagar, controle_credito, operador_id,
                                            total_linhas, importados, registrados, existentes, segregados,
                                            linhas_com_erro)
                values (:id, :l, :c, :i, :a, :o, :dc, :cr, :cp, :cc, :op, :t, :im, :re, :ex, :se, :er)
                """)
                .param("id", cargaId).param("l", lojaId).param("c", chaveNorm).param("i", impressao)
                .param("a", arquivo).param("o", origem).param("dc", dataCorte).param("cr", c.receber())
                .param("cp", c.pagar()).param("cc", c.credito()).param("op", ator.usuarioId())
                .param("t", resumo.totalLinhas()).param("im", resumo.importaveis()).param("re", resumo.registrados())
                .param("ex", resumo.existentes()).param("se", resumo.segregados()).param("er", resumo.comErro())
                .update();

        for (Item item : itens) {
            aplicar(ator, cargaId, item);
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "SALDO_ABERTURA_IMPORTADO", "ABERTURA_CARGA", cargaId.toString(),
                "corte=" + dataCorte + " origem=" + truncar(origem, 80) + " linhas=" + resumo.totalLinhas()
                        + " importados=" + resumo.importaveis() + " registrados=" + resumo.registrados()
                        + " existentes=" + resumo.existentes() + " segregados=" + resumo.segregados() + " erros="
                        + resumo.comErro() + " chave=" + chaveNorm);
        return new ResultadoCarga(obter(lojaId, cargaId), false);
    }

    private void aplicar(SessaoUsuario ator, UUID cargaId, Item item) {
        UUID lojaId = ator.lojaId();
        UUID itemId = UUID.randomUUID();
        Problema p = item.principal();
        jdbc.sql("""
                insert into abertura_titulo (id, loja_id, carga_id, linha, tipo, pessoa_documento, pessoa_nome,
                                             cliente_id, fornecedor_id, documento_ref, vencimento, valor_original,
                                             valor_baixado, saldo, situacao, codigo, mensagem, chave_natural)
                values (:id, :l, :c, :linha, :t, :pd, :pn, :cli, :f, :ref, :v, :o, :b, :s, :sit, :cod, :msg, :ch)
                """)
                .param("id", itemId).param("l", lojaId).param("c", cargaId).param("linha", item.bruta.numero())
                .param("t", item.tipo).param("pd", vazioParaNulo(item.documento, 20))
                .param("pn", vazioParaNulo(item.pessoa, 120))
                .param("cli", item.clienteId).param("f", item.fornecedorId)
                .param("ref", vazioParaNulo(item.referencia, 60)).param("v", item.vencimento)
                .param("o", item.original).param("b", item.baixado).param("s", item.saldo)
                .param("sit", item.situacao).param("cod", p == null ? null : p.codigo())
                .param("msg", p == null ? null : truncar(mensagens(item), 500)).param("ch", item.comErro() ? null : item.chave)
                .update();
        if (!IMPORTADO.equals(item.situacao)) {
            return;
        }
        String descricao = "Saldo de abertura" + (item.referencia.isEmpty() ? "" : " - " + truncar(item.referencia, 60));
        if (RECEBER_FIADO.equals(item.tipo)) {
            // O mesmo bloqueio por cliente da venda: um fiado do cliente não nasce no meio de outra venda dele.
            contasReceber.bloquearCliente(lojaId, item.clienteId);
            contasReceber.gerarAbertura(ator, itemId, item.clienteId, descricao, item.vencimento, item.saldo);
        } else {
            contasPagar.gerarAbertura(ator, itemId, item.fornecedorId, descricao, vazioParaNulo(item.referencia, 60),
                    item.vencimento, item.saldo);
        }
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Carga obter(UUID lojaId, UUID cargaId) {
        CargaLinha c = jdbc.sql(SELECIONAR_CARGA + " where id = :id and loja_id = :l")
                .param("id", cargaId).param("l", lojaId).query(CargaLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "CARGA_NAO_ENCONTRADA",
                        "Carga de saldos de abertura não encontrada."));
        return montar(lojaId, c);
    }

    @Transactional(readOnly = true)
    public List<Carga> listar(UUID lojaId) {
        return jdbc.sql(SELECIONAR_CARGA + " where loja_id = :l order by criado_em desc, id limit 100")
                .param("l", lojaId).query(CargaLinha.class).list().stream().map(c -> resumida(c)).toList();
    }

    /**
     * Itens que aguardam revisão: a última ocorrência de cada linha (tipo, pessoa, vencimento e referência) ainda está
     * segregada. Uma carga posterior que importe a linha corrigida, ou a repita igual, resolve a pendência.
     */
    @Transactional(readOnly = true)
    public List<ItemCarga> segregados(UUID lojaId) {
        return jdbc.sql("""
                select * from (
                    select distinct on (t.chave_natural) t.id, t.linha, t.tipo, t.pessoa_documento, t.pessoa_nome,
                           t.cliente_id, t.fornecedor_id, t.documento_ref, t.vencimento, t.valor_original,
                           t.valor_baixado, t.saldo, t.situacao, t.codigo, t.mensagem, cast(null as uuid) as conta_id,
                           c.criado_em
                    from abertura_titulo t join abertura_carga c on c.id = t.carga_id and c.loja_id = t.loja_id
                    where t.loja_id = :l and t.chave_natural is not null
                    order by t.chave_natural, c.criado_em desc, t.linha desc
                ) ultimo
                where situacao = 'SEGREGADO'
                order by criado_em desc, linha
                """).param("l", lojaId).query(ItemCarga.class).list();
    }

    private static final String SELECIONAR_CARGA = """
            select id, chave_carga, impressao, arquivo_nome, origem_dados, data_corte, controle_receber, controle_pagar,
                   controle_credito, operador_id, total_linhas, importados, registrados, existentes, segregados,
                   linhas_com_erro, criado_em
            from abertura_carga
            """;

    private Carga resumida(CargaLinha c) {
        return new Carga(c.id(), c.chaveCarga(), c.arquivoNome(), c.origemDados(), c.dataCorte(), c.operadorId(),
                c.totalLinhas(), c.importados(), c.registrados(), c.existentes(), c.segregados(), c.linhasComErro(),
                c.criadoEm(), List.of(), null);
    }

    private Carga montar(UUID lojaId, CargaLinha c) {
        List<ItemCarga> itens = jdbc.sql("""
                select t.id, t.linha, t.tipo, t.pessoa_documento, t.pessoa_nome, t.cliente_id, t.fornecedor_id,
                       t.documento_ref, t.vencimento, t.valor_original, t.valor_baixado, t.saldo, t.situacao, t.codigo,
                       t.mensagem,
                       coalesce((select r.id from conta_receber r where r.abertura_titulo_id = t.id),
                                (select p.id from conta_pagar p where p.abertura_titulo_id = t.id)) as conta_id
                from abertura_titulo t where t.carga_id = :c and t.loja_id = :l order by t.linha
                """).param("c", c.id()).param("l", lojaId).query(ItemCarga.class).list();
        List<Ponto> pontos = new ArrayList<>();
        for (ItemCarga i : itens) {
            if (!ERRO.equals(i.situacao()) && i.tipo() != null) {
                String nome = i.pessoaNome() == null ? "" : i.pessoaNome();
                String documento = i.pessoaDocumento() == null ? "" : i.pessoaDocumento();
                pontos.add(new Ponto(i.tipo(), pessoaChave(documento, nome), nome, documento, i.vencimento(),
                        i.saldo(), i.situacao()));
            }
        }
        // O que de fato entrou no financeiro por esta carga: a parcela dos títulos criados, conferida com a planilha.
        Map<String, BigDecimal> financeiro = new HashMap<>();
        financeiro.put(RECEBER_FIADO, soma("""
                select coalesce(sum(p.valor), 0) from conta_receber_parcela p
                join conta_receber r on r.id = p.conta_id and r.loja_id = p.loja_id
                join abertura_titulo t on t.id = r.abertura_titulo_id and t.loja_id = r.loja_id
                where t.carga_id = :c and t.loja_id = :l""", c.id(), lojaId));
        financeiro.put(PAGAR, soma("""
                select coalesce(sum(p.valor), 0) from conta_pagar_parcela p
                join conta_pagar r on r.id = p.conta_id and r.loja_id = p.loja_id
                join abertura_titulo t on t.id = r.abertura_titulo_id and t.loja_id = r.loja_id
                where t.carga_id = :c and t.loja_id = :l""", c.id(), lojaId));
        Conciliacao conciliacao = conciliar(pontos, new Controles(c.controleReceber(), c.controlePagar(),
                c.controleCredito()), c.linhasComErro(), financeiro);
        return new Carga(c.id(), c.chaveCarga(), c.arquivoNome(), c.origemDados(), c.dataCorte(), c.operadorId(),
                c.totalLinhas(), c.importados(), c.registrados(), c.existentes(), c.segregados(), c.linhasComErro(),
                c.criadoEm(), itens, conciliacao);
    }

    private BigDecimal soma(String sql, UUID cargaId, UUID lojaId) {
        return jdbc.sql(sql).param("c", cargaId).param("l", lojaId).query(BigDecimal.class).single();
    }

    // ---------- análise ----------

    private List<Item> analisar(UUID lojaId, List<Linha> linhas, boolean travar) {
        List<Item> itens = new ArrayList<>();
        for (Linha l : linhas) {
            itens.add(validar(l));
        }
        marcarDuplicadasNaPlanilha(itens);
        confrontarComBanco(lojaId, itens, travar);
        for (Item i : itens) {
            i.situacao = i.comErro() ? ERRO : i.segregar() ? SEGREGADO : i.situacao;
        }
        return itens;
    }

    private Item validar(Linha l) {
        Item i = new Item(l);
        i.tipo = TIPOS.get(PlanilhaCarga.chave(l.tipo()).toUpperCase());
        if (i.tipo == null) {
            i.erro("TIPO_INVALIDO", "Tipo \"" + l.tipo() + "\" desconhecido; use FIADO (a receber), PAGAR ou CREDITO.");
        }
        i.documento = l.documento().replaceAll("\\D", "");
        i.pessoa = l.pessoa().trim().replaceAll("\\s+", " ");
        i.referencia = l.referencia().trim();
        if (i.documento.length() > 20 || i.pessoa.length() > 120 || i.referencia.length() > 60) {
            i.erro("CAMPO_LONGO", "Documento (até 20 dígitos), nome (até 120) ou referência (até 60) acima do limite.");
        }
        if (i.documento.isEmpty() && i.pessoa.isEmpty()) {
            i.erro("PESSOA_OBRIGATORIA", "Informe o documento ou o nome do cliente ou fornecedor.");
        }
        boolean credito = CREDITO_FORNECEDOR.equals(i.tipo);
        if (l.vencimento().isBlank()) {
            if (!credito) {
                i.erro("VENCIMENTO_OBRIGATORIO", "Informe o vencimento (aaaa-mm-dd ou dd/mm/aaaa).");
            }
        } else {
            i.vencimento = PlanilhaAbertura.data(l.vencimento());
            if (i.vencimento == null) {
                i.erro("VENCIMENTO_INVALIDO", "Vencimento inválido: use aaaa-mm-dd ou dd/mm/aaaa.");
            }
        }
        BigDecimal original = valor(i, "original", l.original());
        BigDecimal baixado = valor(i, "baixado", l.baixado());
        BigDecimal saldo = valor(i, "saldo", l.saldo());
        if (!i.comErro()) {
            if (baixado == null) {
                baixado = ZERO;
            }
            if (original == null && saldo == null) {
                i.erro("VALOR_OBRIGATORIO", "Informe o saldo ou o valor original.");
            } else {
                if (original == null) {
                    original = saldo.add(baixado);
                }
                BigDecimal calculado = original.subtract(baixado);
                if (original.signum() <= 0) {
                    i.erro("VALOR_INVALIDO", "O valor original deve ser maior que zero.");
                } else if (baixado.compareTo(original) > 0) {
                    i.erro("BAIXADO_ACIMA_DO_ORIGINAL", "O valor já recebido ou pago passa do valor original.");
                } else if (credito && calculado.signum() <= 0) {
                    i.erro("VALOR_INVALIDO", "O crédito deve ter saldo maior que zero.");
                } else {
                    if (saldo == null) {
                        saldo = calculado;
                    } else if (saldo.compareTo(calculado) != 0) {
                        i.segregar("SALDO_DIVERGENTE", "O saldo informado (" + saldo.toPlainString()
                                + ") difere de original menos baixado (" + calculado.toPlainString() + ").");
                    }
                }
            }
        }
        i.original = original;
        i.baixado = baixado;
        i.saldo = saldo;
        if (!i.comErro()) {
            i.pessoaChave = pessoaChave(i.documento, i.pessoa);
            i.chave = sha256(i.tipo + "|" + i.pessoaChave + "|" + (i.vencimento == null ? "" : i.vencimento) + "|"
                    + i.referencia.toLowerCase());
        }
        return i;
    }

    private static BigDecimal valor(Item i, String campo, String bruto) {
        if (bruto.isBlank()) {
            return null;
        }
        try {
            BigDecimal v = PlanilhaCarga.numero(bruto);
            if (v.signum() < 0 || v.compareTo(MAX_VALOR) > 0 || v.stripTrailingZeros().scale() > 2) {
                throw new NumberFormatException(bruto);
            }
            return v.setScale(2);
        } catch (NumberFormatException e) {
            i.erro("VALOR_INVALIDO", "Valor \"" + campo + "\" inválido: use números positivos com até 2 casas decimais.");
            return null;
        }
    }

    private void marcarDuplicadasNaPlanilha(List<Item> itens) {
        Map<String, Item> vistas = new HashMap<>();
        for (Item i : itens) {
            if (i.comErro() || i.chave == null) {
                continue;
            }
            Item primeira = vistas.putIfAbsent(i.chave, i);
            if (primeira != null) {
                i.erro("DUPLICADA_NA_PLANILHA", "A linha repete tipo, pessoa, vencimento e referência da linha "
                        + primeira.bruta.numero() + ". Diferencie pela referência ou some os valores.");
            }
        }
    }

    private void confrontarComBanco(UUID lojaId, List<Item> itens, boolean travar) {
        Set<String> documentos = new LinkedHashSet<>();
        Set<String> chaves = new LinkedHashSet<>();
        for (Item i : itens) {
            if (i.comErro()) {
                continue;
            }
            chaves.add(i.chave);
            if (RECEBER_FIADO.equals(i.tipo) && !i.documento.isEmpty()) {
                documentos.add(i.documento);
            }
        }
        Map<String, ClienteLinha> clientes = new HashMap<>();
        if (!documentos.isEmpty()) {
            jdbc.sql("select id, nome, documento, ativo from cliente where loja_id = :l and documento in (:d)"
                    + (travar ? " for share" : "")).param("l", lojaId).param("d", documentos)
                    .query(ClienteLinha.class).list().forEach(c -> clientes.put(c.documento(), c));
        }
        List<FornecedorLinha> fornecedores = jdbc.sql("""
                select id, nome, regexp_replace(coalesce(documento, ''), '\\D', '', 'g') as documento, ativo
                from fornecedor where loja_id = :l""").param("l", lojaId).query(FornecedorLinha.class).list();
        Map<String, ExistenteLinha> existentes = new HashMap<>();
        if (!chaves.isEmpty()) {
            jdbc.sql("""
                    select chave_natural, situacao, valor_original, valor_baixado, saldo from abertura_titulo
                    where loja_id = :l and situacao in ('IMPORTADO', 'REGISTRADO') and chave_natural in (:c)
                    """).param("l", lojaId).param("c", chaves).query(ExistenteLinha.class).list()
                    .forEach(e -> existentes.put(e.chaveNatural(), e));
        }
        for (Item i : itens) {
            if (i.comErro()) {
                continue;
            }
            if (RECEBER_FIADO.equals(i.tipo)) {
                vincularCliente(i, clientes);
            } else {
                vincularFornecedor(i, fornecedores);
            }
            ExistenteLinha ja = existentes.get(i.chave);
            if (ja != null) {
                boolean igual = ja.valorOriginal().compareTo(i.original) == 0
                        && ja.valorBaixado().compareTo(i.baixado) == 0 && ja.saldo().compareTo(i.saldo) == 0;
                if (igual) {
                    i.situacao = EXISTENTE;
                } else {
                    i.segregar("JA_IMPORTADO_DIVERGENTE", "A linha já foi importada com outros valores (saldo "
                            + ja.saldo().toPlainString() + "); a carga não altera nem duplica o título existente. "
                            + "Ajuste o título pelo financeiro e confira a origem.");
                }
            }
            if (i.situacao == null || !i.situacao.equals(EXISTENTE)) {
                boolean registrar = CREDITO_FORNECEDOR.equals(i.tipo) || i.saldo.signum() == 0;
                i.situacao = registrar ? REGISTRADO : IMPORTADO;
            }
        }
    }

    private void vincularCliente(Item i, Map<String, ClienteLinha> clientes) {
        if (i.documento.isEmpty()) {
            i.segregar("CLIENTE_NAO_VINCULADO", "Dívida sem documento do cliente: não há como ligar ao cadastro. "
                    + "Cadastre o cliente e informe o CPF ou CNPJ.");
            return;
        }
        if (!i.documento.matches("\\d{11}|\\d{14}")) {
            i.segregar("DOCUMENTO_INVALIDO", "O documento do cliente deve ter 11 (CPF) ou 14 (CNPJ) dígitos.");
            return;
        }
        ClienteLinha c = clientes.get(i.documento);
        if (c == null) {
            i.segregar("CLIENTE_NAO_ENCONTRADO", "Não há cliente cadastrado nesta loja com este documento. "
                    + "Cadastre o cliente (CLI-01) e envie a planilha corrigida.");
        } else if (!c.ativo()) {
            i.segregar("CLIENTE_INATIVO", "O cliente está inativo: o fiado exige cadastro válido e ativo.");
        } else {
            i.clienteId = c.id();
            if (!i.pessoa.isEmpty() && !normalizar(c.nome()).equals(normalizar(i.pessoa))) {
                i.aviso("NOME_DIVERGENTE", "O nome da planilha (" + i.pessoa + ") difere do cadastro (" + c.nome()
                        + "); o documento prevalece.");
            }
        }
    }

    private void vincularFornecedor(Item i, List<FornecedorLinha> fornecedores) {
        List<FornecedorLinha> achados = new ArrayList<>();
        if (!i.documento.isEmpty()) {
            fornecedores.stream().filter(f -> f.documento().equals(i.documento)).forEach(achados::add);
        }
        if (achados.isEmpty() && !i.pessoa.isEmpty()) {
            String nome = normalizar(i.pessoa);
            fornecedores.stream().filter(f -> normalizar(f.nome()).equals(nome)).forEach(achados::add);
        }
        if (achados.size() > 1) {
            i.segregar("FORNECEDOR_AMBIGUO", "Mais de um fornecedor corresponde a este documento ou nome.");
        } else if (achados.isEmpty()) {
            i.segregar("FORNECEDOR_NAO_ENCONTRADO", "Não há fornecedor cadastrado nesta loja com este documento ou nome. "
                    + "Cadastre o fornecedor (COM-01) e envie a planilha corrigida.");
        } else if (!achados.get(0).ativo()) {
            i.segregar("FORNECEDOR_INATIVO", "O fornecedor está inativo; reative o cadastro para importar o saldo.");
        } else {
            i.fornecedorId = achados.get(0).id();
        }
    }

    // ---------- resumo e conciliação ----------

    private Analise resumir(LocalDate dataCorte, List<Item> itens, Controles controles) {
        int importaveis = 0;
        int registrados = 0;
        int existentes = 0;
        int segregados = 0;
        int comErro = 0;
        List<LinhaAnalise> linhas = new ArrayList<>();
        List<Ponto> pontos = new ArrayList<>();
        for (Item i : itens) {
            switch (i.situacao) {
                case IMPORTADO -> importaveis++;
                case REGISTRADO -> registrados++;
                case EXISTENTE -> existentes++;
                case SEGREGADO -> segregados++;
                default -> comErro++;
            }
            linhas.add(new LinhaAnalise(i.bruta.numero(), i.tipo, i.pessoa.isEmpty() ? i.bruta.pessoa() : i.pessoa,
                    i.documento, i.referencia, i.vencimento, i.original, i.baixado, i.saldo, i.situacao,
                    List.copyOf(i.problemas)));
            if (!ERRO.equals(i.situacao)) {
                pontos.add(new Ponto(i.tipo, i.pessoaChave, i.pessoa, i.documento, i.vencimento, i.saldo, i.situacao));
            }
        }
        return new Analise(dataCorte, itens.size(), importaveis, registrados, existentes, segregados, comErro, linhas,
                conciliar(pontos, controles, comErro, null));
    }

    /**
     * Concilia o total da planilha por tipo (loja), por pessoa e por vencimento. `financeiro` traz, depois da
     * importação, o que de fato entrou nas contas; na simulação é nulo.
     */
    private Conciliacao conciliar(List<Ponto> pontos, Controles controles, int comErro, Map<String, BigDecimal> financeiro) {
        List<String> divergencias = new ArrayList<>();
        List<String> pendencias = new ArrayList<>();
        List<TotalTipo> totais = new ArrayList<>();
        for (String tipo : ORDEM_TIPOS) {
            List<Ponto> doTipo = pontos.stream().filter(p -> tipo.equals(p.tipo())).toList();
            BigDecimal controle = switch (tipo) {
                case RECEBER_FIADO -> controles.receber();
                case PAGAR -> controles.pagar();
                default -> controles.credito();
            };
            if (doTipo.isEmpty() && controle == null) {
                continue;
            }
            BigDecimal origem = somar(doTipo, null);
            BigDecimal importado = somar(doTipo, IMPORTADO);
            BigDecimal diferencaControle = controle == null ? null : controle.subtract(origem);
            BigDecimal noFinanceiro = financeiro == null ? null : financeiro.get(tipo);
            BigDecimal diferencaFinanceiro = noFinanceiro == null ? null : importado.subtract(noFinanceiro);
            if (diferencaControle != null && diferencaControle.signum() != 0) {
                divergencias.add("Total de controle de " + rotulo(tipo) + " " + controle.toPlainString()
                        + " contra " + origem.toPlainString() + " somado das linhas (diferença "
                        + diferencaControle.toPlainString() + ").");
            }
            if (controle == null) {
                pendencias.add("Sem total de controle para " + rotulo(tipo)
                        + ": informe o total do relatório de origem para conferir a soma.");
            }
            if (diferencaFinanceiro != null && diferencaFinanceiro.signum() != 0) {
                divergencias.add("Saldo importado de " + rotulo(tipo) + " " + importado.toPlainString()
                        + " contra " + noFinanceiro.toPlainString() + " lançado no financeiro.");
            }
            totais.add(new TotalTipo(tipo, doTipo.size(), origem, importado, somar(doTipo, EXISTENTE),
                    somar(doTipo, REGISTRADO), somar(doTipo, SEGREGADO), controle, diferencaControle, noFinanceiro,
                    diferencaFinanceiro));
        }
        long segregados = pontos.stream().filter(p -> SEGREGADO.equals(p.situacao())).count();
        if (segregados > 0) {
            pendencias.add(segregados + " linha(s) segregada(s) para revisão: não geraram título nem bloqueio.");
        }
        if (comErro > 0) {
            pendencias.add(comErro + " linha(s) com erro, não importadas: corrija na planilha.");
        }
        Map<String, TotalPessoa> porPessoa = new TreeMap<>();
        Map<String, TotalVencimento> porVencimento = new TreeMap<>();
        for (Ponto p : pontos) {
            boolean imp = IMPORTADO.equals(p.situacao());
            boolean seg = SEGREGADO.equals(p.situacao());
            String kp = ORDEM_TIPOS.indexOf(p.tipo()) + "|" + p.pessoaChave();
            porPessoa.merge(kp, new TotalPessoa(p.tipo(), p.pessoa(), p.documento(), 1, p.saldo(),
                    imp ? p.saldo() : ZERO, seg ? p.saldo() : ZERO), (a, b) -> new TotalPessoa(a.tipo(),
                    a.pessoa().isEmpty() ? b.pessoa() : a.pessoa(), a.documento(), a.linhas() + 1,
                    a.saldoOrigem().add(b.saldoOrigem()), a.saldoImportado().add(b.saldoImportado()),
                    a.saldoSegregado().add(b.saldoSegregado())));
            String kv = ORDEM_TIPOS.indexOf(p.tipo()) + "|" + (p.vencimento() == null ? "" : p.vencimento());
            porVencimento.merge(kv, new TotalVencimento(p.tipo(), p.vencimento(), 1, p.saldo(), imp ? p.saldo() : ZERO,
                    seg ? p.saldo() : ZERO), (a, b) -> new TotalVencimento(a.tipo(), a.vencimento(), a.linhas() + 1,
                    a.saldoOrigem().add(b.saldoOrigem()), a.saldoImportado().add(b.saldoImportado()),
                    a.saldoSegregado().add(b.saldoSegregado())));
        }
        return new Conciliacao(divergencias.isEmpty(), totais, new ArrayList<>(porPessoa.values()),
                new ArrayList<>(porVencimento.values()), divergencias, pendencias);
    }

    private static BigDecimal somar(List<Ponto> pontos, String situacao) {
        return pontos.stream().filter(p -> situacao == null || situacao.equals(p.situacao())).map(Ponto::saldo)
                .reduce(ZERO, BigDecimal::add);
    }

    private static String rotulo(String tipo) {
        return switch (tipo) {
            case RECEBER_FIADO -> "fiado a receber";
            case PAGAR -> "contas a pagar";
            default -> "créditos com fornecedor";
        };
    }

    // ---------- apoio ----------

    private void validarCorte(LocalDate dataCorte) {
        if (dataCorte == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DATA_CORTE_OBRIGATORIA",
                    "Informe a data de corte dos saldos (o último dia do sistema ou da caderneta anterior).");
        }
        if (dataCorte.isAfter(LocalDate.now(fuso))) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DATA_CORTE_FUTURA",
                    "A data de corte não pode ser futura.");
        }
    }

    private static Controles normalizar(Controles c) {
        if (c == null) {
            return new Controles(null, null, null);
        }
        return new Controles(total(c.receber()), total(c.pagar()), total(c.credito()));
    }

    private static BigDecimal total(BigDecimal v) {
        if (v == null) {
            return null;
        }
        if (v.signum() < 0 || v.compareTo(MAX_VALOR) > 0 || v.stripTrailingZeros().scale() > 2) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TOTAL_CONTROLE_INVALIDO",
                    "O total de controle deve ser positivo, com até 2 casas decimais.");
        }
        return v.setScale(2);
    }

    private static String mensagens(Item item) {
        return item.problemas.stream().filter(p -> !p.gravidade().equals("AVISO")).map(Problema::mensagem)
                .reduce((a, b) -> a + " " + b).orElse("");
    }

    private static String pessoaChave(String documento, String nome) {
        String doc = documento == null ? "" : documento.replaceAll("\\D", "");
        return doc.isEmpty() ? "n:" + normalizar(nome) : "d:" + doc;
    }

    private static String normalizar(String texto) {
        return Normalizer.normalize(texto == null ? "" : texto, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase().trim().replaceAll("\\s+", " ");
    }

    private static String impressao(LocalDate corte, String origem, Controles c, List<Linha> linhas) {
        Map<String, String> base = new LinkedHashMap<>();
        base.put("corte", corte.toString());
        base.put("origem", normalizar(origem));
        base.put("controles", c.receber() + "|" + c.pagar() + "|" + c.credito());
        StringBuilder sb = new StringBuilder();
        base.forEach((k, v) -> sb.append(k).append('=').append(v).append('\n'));
        linhas.forEach(l -> sb.append(l.canonica()).append('\n'));
        return sha256(sb.toString());
    }

    private static String sha256(String base) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(base.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String vazioParaNulo(String valor, int max) {
        return valor == null || valor.isBlank() ? null : truncar(valor.trim(), max);
    }

    private static String truncar(String valor, int max) {
        return valor.length() <= max ? valor : valor.substring(0, max);
    }
}
