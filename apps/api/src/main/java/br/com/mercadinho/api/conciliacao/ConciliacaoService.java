package br.com.mercadinho.api.conciliacao;

import br.com.mercadinho.api.configuracao.FusoDaLoja;
import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Conciliação de cartão e Pix (FIN-02). Compara as transações de um extrato de adquirente ou PSP com os pagamentos
 * e as restituições registrados pelo PDV, por loja, meio e referência externa (NSU, autorização, txid).
 *
 * <p><b>Reimportação:</b> a impressão do conteúdo é única por loja, então o mesmo arquivo não cria nada de novo, e
 * cada transação (loja, tipo, meio, referência) existe uma só vez, mesmo em arquivos que se sobrepõem.
 *
 * <p><b>Somente leitura do PDV:</b> esta classe nunca cria venda, cobrança, baixa de estoque ou movimento de caixa.
 * Uma transação confirmada fora e sem venda (por exemplo, após um timeout) fica PENDENTE e visível; depois que o PDV
 * registrar a venda pela mesma referência (a finalização é idempotente e a referência é única), o reprocessamento a
 * concilia sem repetir nada.
 *
 * <p><b>Recebimento líquido:</b> soma do líquido das vendas menos o líquido dos estornos; a taxa é o bruto menos o
 * líquido informado pela adquirente.
 */
@Service
public class ConciliacaoService {

    public enum Tipo { VENDA, ESTORNO }

    public enum Meio { CARTAO_DEBITO, CARTAO_CREDITO, PIX }

    public enum Acao { ACEITAR_DIVERGENCIA, ESTORNADA_EXTERNAMENTE }

    public record ErroLinha(int linha, String mensagem) {
    }

    public record Arquivo(UUID id, String adquirente, String nomeArquivo, int linhas, int conciliadas, int pendentes,
                          int ignoradas, List<String> referenciasConflitantes, boolean repetido) {
    }

    public record Transacao(UUID id, UUID arquivoId, int linha, Tipo tipo, Meio meio, String referenciaExterna,
                            LocalDate dataTransacao, LocalDate dataCredito, BigDecimal valorBruto, BigDecimal taxa,
                            BigDecimal valorLiquido, String status, String divergencia, BigDecimal valorSistema,
                            UUID vendaId, String resolucaoAcao, String resolucaoMotivo) {
    }

    public record TotalMeio(Meio meio, BigDecimal bruto, BigDecimal taxas, BigDecimal liquido) {
    }

    public record PagamentoSemRetorno(UUID vendaId, long numeroVenda, Meio meio, String referenciaExterna,
                                      BigDecimal valor) {
    }

    /**
     * Tentativa de cartão da maquininha (PDV-05) ainda sem desfecho (INICIADA ou PENDENTE): o terminal pode ter
     * cobrado sem a venda registrada. Fica aqui até ser consultada ou resolvida.
     */
    public record TentativaCartaoPendente(UUID id, String terminal, Meio meio, BigDecimal valor, String status,
                                          String motivo, java.time.OffsetDateTime criadaEm) {
    }

    /** `recebimentoLiquido` = vendas líquidas menos estornos líquidos, no período e por data da transação. */
    public record Resumo(LocalDate de, LocalDate ate, BigDecimal bruto, BigDecimal taxas, BigDecimal estornos,
                         BigDecimal recebimentoLiquido, int conciliadas, int pendentes, int resolvidas,
                         List<TotalMeio> porMeio, List<PagamentoSemRetorno> pagamentosSemRetorno,
                         List<TentativaCartaoPendente> tentativasCartaoPendentes) {
    }

    public record Reprocessamento(int avaliadas, int conciliadas, int pendentes) {
    }

    private record Linha(int numero, Tipo tipo, Meio meio, String referencia, LocalDate data, LocalDate credito,
                         BigDecimal bruto, BigDecimal taxa, BigDecimal liquido) {
    }

    private record Encontrado(BigDecimal valor, UUID vendaId) {
    }

    private record Avaliacao(String status, String divergencia, BigDecimal valorSistema, UUID vendaId) {
    }

    private record TransacaoLinha(UUID id, Tipo tipo, Meio meio, String referencia, BigDecimal bruto) {
    }

    static final int MAX_LINHAS = 5000;
    private static final int MAX_ERROS = 50;
    private static final int LIMITE_PADRAO = 100;
    private static final int LIMITE_MAXIMO = 500;
    private static final BigDecimal MAX_VALOR = new BigDecimal("9999999999.99");

    private static final String SELECT_TRANSACAO = """
            select t.id, t.arquivo_id, t.linha, t.tipo, t.meio, t.referencia_externa, t.data_transacao, t.data_credito,
                   t.valor_bruto, t.taxa, t.valor_liquido, t.status, t.divergencia, t.valor_sistema, t.venda_id,
                   r.acao as resolucao_acao, r.motivo as resolucao_motivo
            from conciliacao_transacao t
            left join conciliacao_resolucao r on r.transacao_id = t.id
            """;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final FusoDaLoja fusos;

    public ConciliacaoService(JdbcClient jdbc, AuditoriaService auditoria,
                              FusoDaLoja fusos) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.fusos = fusos;
    }

    // ---------- importação ----------

    @Transactional
    public Arquivo importar(SessaoUsuario ator, String adquirente, String nomeArquivo, String csv) {
        UUID lojaId = ator.lojaId();
        String adq = adquirente == null ? "" : adquirente.trim();
        if (adq.length() < 2 || adq.length() > 40) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ADQUIRENTE_INVALIDA",
                    "Informe a adquirente ou o PSP do extrato (2 a 40 caracteres).");
        }
        String texto = normalizar(csv);
        List<Linha> linhas = interpretar(texto);
        String impressao = impressao(texto);

        // trava por loja e conteúdo: importações simultâneas do mesmo arquivo terminam numa só
        UUID arquivoId = UUID.randomUUID();
        int criado = jdbc.sql("""
                insert into conciliacao_arquivo (id, loja_id, adquirente, nome_arquivo, impressao, operador_id, linhas)
                values (:id, :loja, :adq, :nome, :imp, :op, :linhas)
                on conflict (loja_id, impressao) do nothing
                """)
                .param("id", arquivoId).param("loja", lojaId).param("adq", adq)
                .param("nome", nomeArquivo == null || nomeArquivo.isBlank() ? null : nomeArquivo.trim())
                .param("imp", impressao).param("op", ator.usuarioId()).param("linhas", linhas.size())
                .update();
        if (criado == 0) {
            UUID existente = jdbc.sql("select id from conciliacao_arquivo where loja_id = :l and impressao = :i")
                    .param("l", lojaId).param("i", impressao).query(UUID.class).single();
            return resumoArquivo(lojaId, existente, true, 0, List.of());
        }

        int ignoradas = 0;
        List<String> conflitos = new ArrayList<>();
        for (Linha l : linhas) {
            Avaliacao av = avaliar(lojaId, l.tipo(), l.meio(), l.referencia(), l.bruto());
            int inserida = jdbc.sql("""
                    insert into conciliacao_transacao (id, loja_id, arquivo_id, linha, tipo, meio, referencia_externa,
                        data_transacao, data_credito, valor_bruto, taxa, valor_liquido, status, divergencia,
                        valor_sistema, venda_id)
                    values (:id, :loja, :arq, :linha, :tipo, :meio, :ref, :data, :credito, :bruto, :taxa, :liquido,
                        :status, :div, :vsis, :venda)
                    on conflict (loja_id, tipo, meio, lower(referencia_externa)) do nothing
                    """)
                    .param("id", UUID.randomUUID()).param("loja", lojaId).param("arq", arquivoId)
                    .param("linha", l.numero()).param("tipo", l.tipo().name()).param("meio", l.meio().name())
                    .param("ref", l.referencia()).param("data", l.data()).param("credito", l.credito())
                    .param("bruto", l.bruto()).param("taxa", l.taxa()).param("liquido", l.liquido())
                    .param("status", av.status()).param("div", av.divergencia())
                    .param("vsis", av.valorSistema()).param("venda", av.vendaId())
                    .update();
            if (inserida == 0) {
                ignoradas++;
                BigDecimal anterior = jdbc.sql("""
                        select valor_bruto from conciliacao_transacao
                        where loja_id = :l and tipo = :t and meio = :m and lower(referencia_externa) = lower(:r)
                        """).param("l", lojaId).param("t", l.tipo().name()).param("m", l.meio().name())
                        .param("r", l.referencia()).query(BigDecimal.class).single();
                if (anterior.compareTo(l.bruto()) != 0) {
                    conflitos.add(l.referencia());
                }
            }
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "CONCILIACAO_IMPORTADA", "CONCILIACAO_ARQUIVO",
                arquivoId.toString(), "adquirente=" + adq + " linhas=" + linhas.size() + " ignoradas=" + ignoradas);
        return resumoArquivo(lojaId, arquivoId, false, ignoradas, conflitos);
    }

    public Arquivo obterArquivo(UUID lojaId, UUID arquivoId) {
        return resumoArquivo(lojaId, arquivoId, false, 0, List.of());
    }

    private Arquivo resumoArquivo(UUID lojaId, UUID arquivoId, boolean repetido, int ignoradas, List<String> conflitos) {
        record Cab(String adquirente, String nomeArquivo, int linhas) {
        }
        Cab cab = jdbc.sql("select adquirente, nome_arquivo, linhas from conciliacao_arquivo where id = :a and loja_id = :l")
                .param("a", arquivoId).param("l", lojaId).query(Cab.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "ARQUIVO_NAO_ENCONTRADO",
                        "Arquivo de conciliação não encontrado nesta loja."));
        int conciliadas = contar(arquivoId, "status = 'CONCILIADA'");
        int pendentes = contar(arquivoId, "status = 'PENDENTE'");
        return new Arquivo(arquivoId, cab.adquirente(), cab.nomeArquivo(), cab.linhas(), conciliadas, pendentes,
                ignoradas, conflitos, repetido);
    }

    private int contar(UUID arquivoId, String condicao) {
        return jdbc.sql("select count(*) from conciliacao_transacao where arquivo_id = :a and " + condicao)
                .param("a", arquivoId).query(Integer.class).single();
    }

    // ---------- consulta ----------

    public List<Transacao> listar(UUID lojaId, String status, Meio meio, LocalDate de, LocalDate ate,
                                  UUID vendaId, int limite, int deslocamento) {
        if (status != null && !Set.of("CONCILIADA", "PENDENTE", "RESOLVIDA").contains(status)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "STATUS_INVALIDO",
                    "Status deve ser CONCILIADA, PENDENTE ou RESOLVIDA.");
        }
        return jdbc.sql(SELECT_TRANSACAO + """
                where t.loja_id = :l
                  and (cast(:status as varchar) is null or t.status = cast(:status as varchar))
                  and (cast(:meio as varchar) is null or t.meio = cast(:meio as varchar))
                  and (cast(:de as date) is null or t.data_transacao >= cast(:de as date))
                  and (cast(:ate as date) is null or t.data_transacao <= cast(:ate as date))
                  and (cast(:venda as uuid) is null or t.venda_id = cast(:venda as uuid))
                order by t.data_transacao desc, t.referencia_externa, t.id
                limit :limite offset :desloc
                """)
                .param("l", lojaId).param("status", status).param("meio", meio == null ? null : meio.name())
                .param("de", de).param("ate", ate).param("venda", vendaId)
                .param("limite", limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO))
                .param("desloc", Math.max(deslocamento, 0))
                .query(Transacao.class).list();
    }

    public Transacao obter(UUID lojaId, UUID transacaoId) {
        return jdbc.sql(SELECT_TRANSACAO + " where t.loja_id = :l and t.id = :id")
                .param("l", lojaId).param("id", transacaoId).query(Transacao.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "TRANSACAO_NAO_ENCONTRADA",
                        "Transação de conciliação não encontrada nesta loja."));
    }

    public Resumo resumo(UUID lojaId, LocalDate de, LocalDate ate) {
        if (de != null && ate != null && ate.isBefore(de)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PERIODO_INVALIDO", "A data final é anterior à inicial.");
        }
        record Soma(Tipo tipo, Meio meio, BigDecimal bruto, BigDecimal taxas, BigDecimal liquido) {
        }
        List<Soma> somas = jdbc.sql("""
                select tipo, meio, sum(valor_bruto) as bruto, sum(taxa) as taxas, sum(valor_liquido) as liquido
                from conciliacao_transacao
                where loja_id = :l
                  and (cast(:de as date) is null or data_transacao >= cast(:de as date))
                  and (cast(:ate as date) is null or data_transacao <= cast(:ate as date))
                group by tipo, meio
                """).param("l", lojaId).param("de", de).param("ate", ate).query(Soma.class).list();
        BigDecimal bruto = BigDecimal.ZERO;
        BigDecimal taxas = BigDecimal.ZERO;
        BigDecimal estornos = BigDecimal.ZERO;
        BigDecimal liquido = BigDecimal.ZERO;
        Map<Meio, BigDecimal[]> porMeio = new java.util.EnumMap<>(Meio.class);
        for (Soma s : somas) {
            BigDecimal[] acc = porMeio.computeIfAbsent(s.meio(), m -> new BigDecimal[] {BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO});
            if (s.tipo() == Tipo.VENDA) {
                bruto = bruto.add(s.bruto());
                taxas = taxas.add(s.taxas());
                liquido = liquido.add(s.liquido());
                acc[0] = acc[0].add(s.bruto());
                acc[1] = acc[1].add(s.taxas());
                acc[2] = acc[2].add(s.liquido());
            } else {
                estornos = estornos.add(s.liquido());
                liquido = liquido.subtract(s.liquido());
                acc[2] = acc[2].subtract(s.liquido());
            }
        }
        List<TotalMeio> totais = porMeio.entrySet().stream()
                .map(e -> new TotalMeio(e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[2])).toList();

        record Contagem(String status, int total) {
        }
        Map<String, Integer> contagens = new java.util.HashMap<>();
        jdbc.sql("""
                select status, count(*)::int as total from conciliacao_transacao
                where loja_id = :l
                  and (cast(:de as date) is null or data_transacao >= cast(:de as date))
                  and (cast(:ate as date) is null or data_transacao <= cast(:ate as date))
                group by status
                """).param("l", lojaId).param("de", de).param("ate", ate).query(Contagem.class).list()
                .forEach(c -> contagens.put(c.status(), c.total()));

        // pagamentos do PDV em cartão ou Pix sem nenhuma transação no extrato importado: ainda não confirmados
        List<PagamentoSemRetorno> semRetorno = jdbc.sql("""
                select v.id as venda_id, v.numero as numero_venda, p.meio, p.referencia_externa, p.valor
                from venda_pagamento p
                join venda v on v.id = p.venda_id and v.loja_id = p.loja_id
                where p.loja_id = :l and p.meio <> 'DINHEIRO'
                  and (cast(:de as date) is null or v.criado_em >= cast(:de as date)::timestamp at time zone :fuso)
                  and (cast(:ate as date) is null or v.criado_em < (cast(:ate as date) + 1)::timestamp at time zone :fuso)
                  and not exists (select 1 from conciliacao_transacao t
                                  where t.loja_id = p.loja_id and t.tipo = 'VENDA' and t.meio = p.meio
                                    and lower(t.referencia_externa) = lower(p.referencia_externa))
                order by v.criado_em, p.id
                """).param("l", lojaId).param("de", de).param("ate", ate).param("fuso", fusos.de(lojaId).getId())
                .query(PagamentoSemRetorno.class).list();

        List<TentativaCartaoPendente> tentativas = jdbc.sql("""
                select id, terminal, meio, valor, status, motivo, criada_em
                from cartao_transacao where loja_id = :l and status in ('INICIADA', 'PENDENTE')
                order by criada_em, id
                """).param("l", lojaId).query(TentativaCartaoPendente.class).list();

        return new Resumo(de, ate, bruto, taxas, estornos, liquido, contagens.getOrDefault("CONCILIADA", 0),
                contagens.getOrDefault("PENDENTE", 0), contagens.getOrDefault("RESOLVIDA", 0), totais, semRetorno,
                tentativas);
    }

    // ---------- reprocessamento e resolução ----------

    /**
     * Reavalia as pendências contra o PDV atual. Idempotente: transação já conciliada ou resolvida não muda, e nada
     * é gravado no PDV. Serializado por loja para não concorrer com outro reprocessamento ou resolução.
     */
    @Transactional
    public Reprocessamento reprocessar(SessaoUsuario ator) {
        UUID lojaId = ator.lojaId();
        travarLoja(lojaId);
        List<TransacaoLinha> pendentes = jdbc.sql("""
                select id, tipo, meio, referencia_externa as referencia, valor_bruto as bruto
                from conciliacao_transacao where loja_id = :l and status = 'PENDENTE'
                order by data_transacao, id
                """).param("l", lojaId).query(TransacaoLinha.class).list();
        int conciliadas = 0;
        for (TransacaoLinha t : pendentes) {
            Avaliacao av = avaliar(lojaId, t.tipo(), t.meio(), t.referencia(), t.bruto());
            jdbc.sql("""
                    update conciliacao_transacao
                    set status = :status, divergencia = :div, valor_sistema = :vsis, venda_id = :venda,
                        atualizado_em = now()
                    where id = :id and loja_id = :l and status = 'PENDENTE'
                    """).param("status", av.status()).param("div", av.divergencia()).param("vsis", av.valorSistema())
                    .param("venda", av.vendaId()).param("id", t.id()).param("l", lojaId).update();
            if ("CONCILIADA".equals(av.status())) {
                conciliadas++;
                auditoria.registrar(lojaId, ator.usuarioId(), "CONCILIACAO_REPROCESSADA", "CONCILIACAO_TRANSACAO",
                        t.id().toString(), "referencia=" + t.referencia() + " conciliada");
            }
        }
        return new Reprocessamento(pendentes.size(), conciliadas, pendentes.size() - conciliadas);
    }

    @Transactional
    public Transacao resolver(SessaoUsuario ator, UUID transacaoId, Acao acao, String motivo) {
        UUID lojaId = ator.lojaId();
        String motivoNorm = motivo == null ? "" : motivo.trim();
        if (motivoNorm.length() < 3 || motivoNorm.length() > 300) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_OBRIGATORIO",
                    "Informe o motivo da resolução (3 a 300 caracteres).");
        }
        travarLoja(lojaId);
        record Atual(String status, String divergencia, BigDecimal valorSistema) {
        }
        Atual atual = jdbc.sql("""
                select status, divergencia, valor_sistema from conciliacao_transacao
                where id = :id and loja_id = :l for update
                """).param("id", transacaoId).param("l", lojaId).query(Atual.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "TRANSACAO_NAO_ENCONTRADA",
                        "Transação de conciliação não encontrada nesta loja."));
        if (!"PENDENTE".equals(atual.status())) {
            throw new NegocioException(HttpStatus.CONFLICT, "TRANSACAO_NAO_PENDENTE",
                    "Só transações pendentes podem ser resolvidas; esta está " + atual.status() + ".");
        }
        if (acao == Acao.ESTORNADA_EXTERNAMENTE && !"SEM_REGISTRO".equals(atual.divergencia())) {
            throw new NegocioException(HttpStatus.CONFLICT, "ACAO_INCOMPATIVEL",
                    "ESTORNADA_EXTERNAMENTE vale só para transação sem registro no PDV.");
        }
        jdbc.sql("""
                insert into conciliacao_resolucao (id, loja_id, transacao_id, acao, motivo, operador_id, divergencia, valor_sistema)
                values (:id, :l, :t, :acao, :motivo, :op, :div, :vsis)
                """).param("id", UUID.randomUUID()).param("l", lojaId).param("t", transacaoId)
                .param("acao", acao.name()).param("motivo", motivoNorm).param("op", ator.usuarioId())
                .param("div", atual.divergencia()).param("vsis", atual.valorSistema()).update();
        jdbc.sql("update conciliacao_transacao set status = 'RESOLVIDA', atualizado_em = now() where id = :id and loja_id = :l")
                .param("id", transacaoId).param("l", lojaId).update();
        auditoria.registrar(lojaId, ator.usuarioId(), "CONCILIACAO_DIVERGENCIA_RESOLVIDA", "CONCILIACAO_TRANSACAO",
                transacaoId.toString(), "acao=" + acao + " divergencia=" + atual.divergencia() + " motivo=" + motivoNorm);
        return obter(lojaId, transacaoId);
    }

    private void travarLoja(UUID lojaId) {
        jdbc.sql("select id from loja where id = :l for update").param("l", lojaId).query(UUID.class).single();
    }

    // ---------- comparação com o PDV ----------

    private Avaliacao avaliar(UUID lojaId, Tipo tipo, Meio meio, String referencia, BigDecimal bruto) {
        List<Encontrado> achados = tipo == Tipo.VENDA
                ? jdbc.sql("""
                        select p.valor, p.venda_id from venda_pagamento p
                        where p.loja_id = :l and p.meio = :m and lower(p.referencia_externa) = lower(:r)
                        """).param("l", lojaId).param("m", meio.name()).param("r", referencia)
                        .query(Encontrado.class).list()
                : jdbc.sql("""
                        select r.valor, d.venda_id from venda_devolucao_restituicao r
                        join venda_devolucao d on d.id = r.devolucao_id and d.loja_id = r.loja_id
                        where r.loja_id = :l and r.meio = :m and lower(r.referencia_externa) = lower(:r)
                        """).param("l", lojaId).param("m", meio.name()).param("r", referencia)
                        .query(Encontrado.class).list();
        if (achados.isEmpty()) {
            return new Avaliacao("PENDENTE", "SEM_REGISTRO", null, null);
        }
        Encontrado e = achados.get(0);
        if (e.valor().compareTo(bruto) != 0) {
            return new Avaliacao("PENDENTE", "VALOR_DIFERENTE", e.valor(), e.vendaId());
        }
        return new Avaliacao("CONCILIADA", null, e.valor(), e.vendaId());
    }

    // ---------- leitura do arquivo ----------

    private static String normalizar(String csv) {
        if (csv == null) {
            return "";
        }
        String t = csv.startsWith("﻿") ? csv.substring(1) : csv;
        return t.replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    private static String impressao(String texto) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(texto.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Colunas (cabeçalho obrigatório, ordem livre): tipo (VENDA ou ESTORNO), meio (CARTAO_DEBITO, CARTAO_CREDITO ou
     * PIX), referencia, data, bruto e, ao menos um entre taxa e liquido; data_credito é opcional. Separador ponto e
     * vírgula (ou vírgula), valores com vírgula ou ponto decimal, datas aaaa-mm-dd ou dd/mm/aaaa. O arquivo é aceito
     * inteiro ou recusado inteiro, com os erros por linha.
     */
    static List<Linha> interpretar(String texto) {
        if (texto.isEmpty()) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ARQUIVO_VAZIO", "O arquivo está vazio.");
        }
        String[] linhas = texto.split("\n", -1);
        char sep = linhas[0].contains(";") ? ';' : ',';
        List<String> cab = dividir(linhas[0], sep).stream().map(c -> c.trim().toLowerCase(Locale.ROOT)).toList();
        for (String obrigatoria : List.of("tipo", "meio", "referencia", "data", "bruto")) {
            if (!cab.contains(obrigatoria)) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "CABECALHO_INVALIDO",
                        "Cabeçalho sem a coluna obrigatória '" + obrigatoria
                                + "'. Use: tipo;meio;referencia;data;data_credito;bruto;taxa;liquido.");
            }
        }
        if (!cab.contains("taxa") && !cab.contains("liquido")) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CABECALHO_INVALIDO",
                    "Informe a coluna 'taxa' ou 'liquido'.");
        }
        List<ErroLinha> erros = new ArrayList<>();
        List<Linha> saida = new ArrayList<>();
        Set<String> vistas = new HashSet<>();
        for (int i = 1; i < linhas.length; i++) {
            if (linhas[i].isBlank()) {
                continue;
            }
            int numero = i + 1;
            try {
                List<String> c = dividir(linhas[i], sep);
                Linha l = linha(numero, cab, c);
                if (!vistas.add(l.tipo() + "|" + l.meio() + "|" + l.referencia().toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("transação repetida no arquivo (mesmo tipo, meio e referência)");
                }
                saida.add(l);
            } catch (IllegalArgumentException e) {
                erros.add(new ErroLinha(numero, e.getMessage()));
            }
            if (erros.size() >= MAX_ERROS) {
                break;
            }
        }
        if (saida.size() > MAX_LINHAS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ARQUIVO_GRANDE_DEMAIS",
                    "O arquivo passa de " + MAX_LINHAS + " transações; divida por período.");
        }
        if (erros.isEmpty() && saida.isEmpty()) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ARQUIVO_VAZIO", "O arquivo não tem transações.");
        }
        if (!erros.isEmpty()) {
            String detalhe = erros.stream().map(e -> "linha " + e.linha() + ": " + e.mensagem())
                    .reduce((a, b) -> a + "; " + b).orElse("");
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ARQUIVO_INVALIDO",
                    "Arquivo recusado, nada foi importado. " + detalhe);
        }
        return saida;
    }

    private static Linha linha(int numero, List<String> cab, List<String> c) {
        if (c.size() != cab.size()) {
            throw new IllegalArgumentException("esperadas " + cab.size() + " colunas, encontradas " + c.size());
        }
        java.util.function.Function<String, String> col = nome -> {
            int idx = cab.indexOf(nome);
            return idx < 0 ? "" : c.get(idx).trim();
        };
        Tipo tipo;
        Meio meio;
        try {
            tipo = Tipo.valueOf(col.apply("tipo").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("tipo deve ser VENDA ou ESTORNO");
        }
        try {
            meio = Meio.valueOf(col.apply("meio").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("meio deve ser CARTAO_DEBITO, CARTAO_CREDITO ou PIX");
        }
        String ref = col.apply("referencia");
        if (ref.isEmpty() || ref.length() > 80) {
            throw new IllegalArgumentException("referencia obrigatória (até 80 caracteres)");
        }
        LocalDate data = data(col.apply("data"), "data");
        String cred = col.apply("data_credito");
        LocalDate credito = cred.isEmpty() ? null : data(cred, "data_credito");
        if (credito != null && credito.isBefore(data)) {
            throw new IllegalArgumentException("data_credito anterior à data da transação");
        }
        BigDecimal bruto = valor(col.apply("bruto"), "bruto");
        if (bruto.signum() <= 0) {
            throw new IllegalArgumentException("bruto deve ser maior que zero");
        }
        String taxaTxt = col.apply("taxa");
        String liqTxt = col.apply("liquido");
        BigDecimal taxa = taxaTxt.isEmpty() ? null : valor(taxaTxt, "taxa");
        BigDecimal liquido = liqTxt.isEmpty() ? null : valor(liqTxt, "liquido");
        if (taxa == null && liquido == null) {
            throw new IllegalArgumentException("informe taxa ou liquido");
        }
        if (taxa == null) {
            taxa = bruto.subtract(liquido);
        }
        if (liquido == null) {
            liquido = bruto.subtract(taxa);
        }
        if (taxa.signum() < 0 || taxa.compareTo(bruto) > 0) {
            throw new IllegalArgumentException("taxa deve estar entre zero e o valor bruto");
        }
        if (bruto.subtract(taxa).compareTo(liquido) != 0) {
            throw new IllegalArgumentException("liquido diferente de bruto menos taxa");
        }
        return new Linha(numero, tipo, meio, ref, data, credito, bruto, taxa, liquido);
    }

    private static LocalDate data(String texto, String campo) {
        try {
            if (texto.matches("\\d{2}/\\d{2}/\\d{4}")) {
                return LocalDate.of(Integer.parseInt(texto.substring(6)), Integer.parseInt(texto.substring(3, 5)),
                        Integer.parseInt(texto.substring(0, 2)));
            }
            return LocalDate.parse(texto);
        } catch (java.time.DateTimeException | NumberFormatException e) {
            throw new IllegalArgumentException(campo + " inválida (use aaaa-mm-dd ou dd/mm/aaaa)");
        }
    }

    private static BigDecimal valor(String texto, String campo) {
        String t = texto.trim();
        if (t.contains(",")) {
            t = t.replace(".", "").replace(',', '.');
        }
        try {
            BigDecimal v = new BigDecimal(t);
            if (v.scale() > 2 || v.abs().compareTo(MAX_VALOR) > 0) {
                throw new IllegalArgumentException(campo + " deve ter até 2 casas decimais e caber em 10 dígitos");
            }
            return v.setScale(2);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(campo + " não é um número válido");
        }
    }

    /** Divide uma linha respeitando aspas duplas (o separador dentro de aspas não divide). */
    private static List<String> dividir(String linha, char sep) {
        List<String> campos = new ArrayList<>();
        StringBuilder atual = new StringBuilder();
        boolean aspas = false;
        for (int i = 0; i < linha.length(); i++) {
            char ch = linha.charAt(i);
            if (ch == '"') {
                if (aspas && i + 1 < linha.length() && linha.charAt(i + 1) == '"') {
                    atual.append('"');
                    i++;
                } else {
                    aspas = !aspas;
                }
            } else if (ch == sep && !aspas) {
                campos.add(atual.toString());
                atual.setLength(0);
            } else {
                atual.append(ch);
            }
        }
        campos.add(atual.toString());
        return campos;
    }
}
