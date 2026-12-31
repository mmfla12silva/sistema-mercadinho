package br.com.mercadinho.api.cliente;

import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.financeiro.ContaReceberService;
import br.com.mercadinho.api.financeiro.ContaReceberService.SituacaoFiado;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Cadastro de clientes da loja (CLI-01). Dados mínimos: nome e documento (CPF ou CNPJ válido, só dígitos); telefone
 * e e-mail são opcionais. O cliente é sempre da loja da sessão. Duplicidade: o mesmo documento, ou o mesmo nome
 * com o mesmo telefone, é recusado com 409 {@code CLIENTE_DUPLICADO} informando o cadastro existente; o banco
 * garante isso também sob requisições simultâneas.
 *
 * <p><b>Privacidade:</b> o documento e o contato completos só aparecem para quem tem {@code CLIENTE_GERENCIAR};
 * os demais perfis veem o documento mascarado e não veem contato. O histórico (vendas e títulos de fiado) exige
 * {@code CLIENTE_GERENCIAR} ou {@code FINANCEIRO_CONSULTAR}. Toda criação e alteração é auditada com operador e loja,
 * sem repetir o documento inteiro nem o nome no log (a auditoria é imutável, então dados pessoais nela não poderiam
 * ser anonimizados depois).
 *
 * <p><b>Cadastro válido</b> para vender fiado ou identificar o cliente numa venda: existe na loja e está ativo.
 * Inativar um cliente com saldo de fiado em aberto é recusado.
 */
@Service
public class ClienteService {

    public record Cliente(UUID id, String nome, String documento, boolean documentoMascarado, String telefone,
                          String email, boolean ativo, OffsetDateTime criadoEm, OffsetDateTime atualizadoEm) {
    }

    public record Dados(String nome, String documento, String telefone, String email) {
    }

    public record AlteracaoDados(String nome, String documento, String telefone, String email, Boolean ativo) {
    }

    public record VendaDoCliente(UUID id, long numero, OffsetDateTime criadoEm, BigDecimal total, String status,
                                 BigDecimal fiado) {
    }

    public record TituloDoCliente(UUID id, int numero, UUID vendaId, BigDecimal valor, BigDecimal saldo,
                                  java.time.LocalDate vencimento, Integer prazoDias, OffsetDateTime criadoEm) {
    }

    public record Historico(UUID clienteId, SituacaoFiado fiado, List<VendaDoCliente> vendas,
                            List<TituloDoCliente> titulos) {
    }

    private record Linha(UUID id, String nome, String documento, String telefone, String email, boolean ativo,
                         OffsetDateTime criadoEm, OffsetDateTime atualizadoEm) {
    }

    private static final String SELECT = """
            select id, nome, documento, telefone, email, ativo, criado_em, atualizado_em from cliente
            """;
    private static final int LIMITE_PADRAO = 30;
    private static final int LIMITE_MAXIMO = 100;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final ContaReceberService contas;
    /** Transação própria para consultar o cadastro existente depois que o banco abortou a transação do pedido. */
    private final TransactionTemplate consultaIndependente;

    public ClienteService(JdbcClient jdbc, AuditoriaService auditoria, ContaReceberService contas,
                          PlatformTransactionManager transacoes) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.contas = contas;
        this.consultaIndependente = new TransactionTemplate(transacoes);
        this.consultaIndependente.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.consultaIndependente.setReadOnly(true);
    }

    // ---------- cadastro ----------

    @Transactional
    public Cliente cadastrar(SessaoUsuario ator, Dados dados) {
        UUID lojaId = ator.lojaId();
        String nome = nomeValido(dados == null ? null : dados.nome());
        String documento = documentoValido(dados.documento());
        String telefone = telefoneValido(dados.telefone());
        String email = emailValido(dados.email());
        conferirDuplicidade(lojaId, null, nome, documento, telefone);
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    insert into cliente (id, loja_id, nome, nome_normalizado, documento, telefone, email, criado_por)
                    values (:id, :l, :n, :nn, :d, :t, :e, :u)
                    """).param("id", id).param("l", lojaId).param("n", nome).param("nn", normalizar(nome))
                    .param("d", documento).param("t", telefone).param("e", email).param("u", ator.usuarioId()).update();
        } catch (DuplicateKeyException e) {
            throw duplicadoAposConflito(lojaId, null, nome, documento, telefone);
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "CLIENTE_CADASTRADO", "CLIENTE", id.toString(),
                "documento=" + mascara(documento) + (telefone == null ? "" : " telefone=informado"));
        return obter(ator, id);
    }

    /**
     * Altera nome, contato e situação. Trocar o documento ou inativar exige {@code CLIENTE_GERENCIAR}. Os valores
     * ausentes ficam como estão. Inativar com fiado em aberto é recusado (409 CLIENTE_COM_FIADO_ABERTO).
     */
    @Transactional
    public Cliente alterar(SessaoUsuario ator, UUID clienteId, AlteracaoDados a) {
        UUID lojaId = ator.lojaId();
        Linha atual = jdbc.sql(SELECT + " where id = :id and loja_id = :l for update")
                .param("id", clienteId).param("l", lojaId).query(Linha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "CLIENTE_NAO_ENCONTRADO",
                        "Cliente não encontrado nesta loja."));
        if (Boolean.TRUE.equals(jdbc.sql("select anonimizado_em is not null from cliente where id = :id")
                .param("id", clienteId).query(Boolean.class).single())) {
            throw new NegocioException(HttpStatus.CONFLICT, "CLIENTE_ANONIMIZADO",
                    "O cadastro foi anonimizado e não pode mais ser alterado. Cadastre o cliente de novo, se necessário.");
        }
        boolean gerencia = ator.permissoes().contains(Permissao.CLIENTE_GERENCIAR);
        String nome = a.nome() == null ? atual.nome() : nomeValido(a.nome());
        String documento = a.documento() == null ? atual.documento() : documentoValido(a.documento());
        String telefone = a.telefone() == null ? atual.telefone() : telefoneValido(a.telefone());
        String email = a.email() == null ? atual.email() : emailValido(a.email());
        boolean ativo = a.ativo() == null ? atual.ativo() : a.ativo();
        if ((!documento.equals(atual.documento()) || ativo != atual.ativo()) && !gerencia) {
            throw new NegocioException(HttpStatus.FORBIDDEN, "ACESSO_NEGADO",
                    "Alterar o documento ou inativar o cliente exige a permissão de gerenciar clientes.");
        }
        if (!ativo && atual.ativo()) {
            SituacaoFiado fiado = contas.situacaoFiado(lojaId, clienteId);
            if (fiado.bloqueado()) {
                throw new NegocioException(HttpStatus.CONFLICT, "CLIENTE_COM_FIADO_ABERTO",
                        "O cliente tem fiado em aberto (" + fiado.saldoEmAberto().toPlainString()
                                + "). Quite o saldo antes de inativar o cadastro.");
            }
        }
        conferirDuplicidade(lojaId, clienteId, nome, documento, telefone);
        try {
            jdbc.sql("""
                    update cliente set nome = :n, nome_normalizado = :nn, documento = :d, telefone = :t, email = :e,
                                       ativo = :a, atualizado_por = :u, atualizado_em = now()
                    where id = :id and loja_id = :l
                    """).param("n", nome).param("nn", normalizar(nome)).param("d", documento).param("t", telefone)
                    .param("e", email).param("a", ativo).param("u", ator.usuarioId()).param("id", clienteId)
                    .param("l", lojaId).update();
        } catch (DuplicateKeyException e) {
            throw duplicadoAposConflito(lojaId, clienteId, nome, documento, telefone);
        }
        List<String> mudancas = new ArrayList<>();
        if (!nome.equals(atual.nome())) {
            mudancas.add("nome alterado");
        }
        if (!documento.equals(atual.documento())) {
            mudancas.add("documento=" + mascara(atual.documento()) + "->" + mascara(documento));
        }
        if (!java.util.Objects.equals(telefone, atual.telefone())) {
            mudancas.add("telefone alterado");
        }
        if (!java.util.Objects.equals(email, atual.email())) {
            mudancas.add("email alterado");
        }
        if (ativo != atual.ativo()) {
            mudancas.add("ativo=" + atual.ativo() + "->" + ativo);
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "CLIENTE_ALTERADO", "CLIENTE", clienteId.toString(),
                mudancas.isEmpty() ? "sem mudanças" : String.join("; ", mudancas));
        return obter(ator, clienteId);
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Cliente obter(SessaoUsuario ator, UUID clienteId) {
        Linha l = jdbc.sql(SELECT + " where id = :id and loja_id = :l")
                .param("id", clienteId).param("l", ator.lojaId()).query(Linha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "CLIENTE_NAO_ENCONTRADO",
                        "Cliente não encontrado nesta loja."));
        return visao(ator, l);
    }

    /** Busca exata pelo documento (com ou sem pontuação). 404 se não houver cadastro. */
    @Transactional(readOnly = true)
    public Cliente porDocumento(SessaoUsuario ator, String documento) {
        String d = documentoValido(documento);
        Linha l = jdbc.sql(SELECT + " where loja_id = :l and documento = :d").param("l", ator.lojaId()).param("d", d)
                .query(Linha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "CLIENTE_NAO_ENCONTRADO",
                        "Nenhum cliente desta loja com este documento."));
        return visao(ator, l);
    }

    /** Busca parcial por nome, documento ou telefone; por padrão só clientes ativos. */
    @Transactional(readOnly = true)
    public List<Cliente> buscar(SessaoUsuario ator, String q, boolean incluirInativos, int limite, int deslocamento) {
        String texto = q == null ? "" : q.trim();
        String digitos = texto.replaceAll("\\D", "");
        String nome = "%" + normalizar(texto).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.sql(SELECT + """
                 where loja_id = :l and (:inativos or ativo)
                   and (:vazio or nome_normalizado like :nome escape '\\'
                        or (length(cast(:dig as varchar)) >= 3 and (documento like :dig2 or telefone like :dig2)))
                 order by nome_normalizado, id limit :lim offset :off
                """).param("l", ator.lojaId()).param("inativos", incluirInativos).param("vazio", texto.isEmpty())
                .param("nome", nome).param("dig", digitos).param("dig2", "%" + digitos + "%")
                .param("lim", limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO))
                .param("off", Math.max(deslocamento, 0))
                .query(Linha.class).list().stream().map(l -> visao(ator, l)).toList();
    }

    /** Saldo de fiado do cliente: serve ao PDV para avisar o bloqueio antes de fechar a venda. */
    @Transactional(readOnly = true)
    public SituacaoFiado situacaoFiado(UUID lojaId, UUID clienteId) {
        existir(lojaId, clienteId);
        return contas.situacaoFiado(lojaId, clienteId);
    }

    @Transactional
    public Historico historico(SessaoUsuario ator, UUID clienteId) {
        UUID lojaId = ator.lojaId();
        existir(lojaId, clienteId);
        Historico h = carregarHistorico(lojaId, clienteId);
        auditoria.registrar(lojaId, ator.usuarioId(), "CLIENTE_HISTORICO_CONSULTADO", "CLIENTE", clienteId.toString(),
                "vendas=" + h.vendas().size() + " titulos=" + h.titulos().size());
        return h;
    }

    private Historico carregarHistorico(UUID lojaId, UUID clienteId) {
        List<VendaDoCliente> vendas = jdbc.sql("""
                select v.id, v.numero, v.criado_em, v.total, v.status,
                       coalesce((select sum(c.valor_bruto) from conta_receber c
                                 where c.venda_id = v.id and c.loja_id = v.loja_id and c.origem = 'FIADO'), 0) as fiado
                from venda v where v.loja_id = :l and v.cliente_id = :c
                order by v.criado_em desc, v.id limit 200
                """).param("l", lojaId).param("c", clienteId).query(VendaDoCliente.class).list();
        List<TituloDoCliente> titulos = jdbc.sql("""
                select c.id, c.numero, c.venda_id, c.valor_bruto as valor, p.valor - p.valor_recebido - p.valor_abatido as saldo,
                       p.vencimento, c.prazo_dias, c.criado_em
                from conta_receber c join conta_receber_parcela p on p.conta_id = c.id and p.loja_id = c.loja_id
                where c.loja_id = :l and c.cliente_id = :c and c.origem = 'FIADO'
                order by c.criado_em desc, c.id limit 200
                """).param("l", lojaId).param("c", clienteId).query(TituloDoCliente.class).list();
        return new Historico(clienteId, contas.situacaoFiado(lojaId, clienteId), vendas, titulos);
    }

    // ---------- privacidade (SEC-01) ----------

    /** Cadastro completo, sem máscara, mais o histórico: o que a loja guarda sobre o titular. */
    public record DadosDoTitular(OffsetDateTime geradoEm, UUID clienteId, String nome, String documento,
                                 String telefone, String email, boolean ativo, boolean anonimizado,
                                 OffsetDateTime criadoEm, Historico historico) {
    }

    /**
     * Exporta tudo o que a loja guarda sobre o cliente (atende o pedido de acesso do titular). Quem chama já foi
     * autorizado pelo controlador; a exportação é auditada sem repetir nenhum dado pessoal.
     */
    @Transactional
    public DadosDoTitular dadosDoTitular(SessaoUsuario ator, UUID clienteId) {
        UUID lojaId = ator.lojaId();
        Linha l = jdbc.sql(SELECT + " where id = :id and loja_id = :l").param("id", clienteId).param("l", lojaId)
                .query(Linha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "CLIENTE_NAO_ENCONTRADO",
                        "Cliente não encontrado nesta loja."));
        boolean anonimizado = Boolean.TRUE.equals(jdbc.sql("select anonimizado_em is not null from cliente where id = :id")
                .param("id", clienteId).query(Boolean.class).single());
        Historico h = carregarHistorico(lojaId, clienteId);
        auditoria.registrar(lojaId, ator.usuarioId(), "DADOS_TITULAR_EXPORTADOS", "CLIENTE", clienteId.toString(),
                "vendas=" + h.vendas().size() + " titulos=" + h.titulos().size());
        return new DadosDoTitular(OffsetDateTime.now(), clienteId, l.nome(), l.documento(), l.telefone(), l.email(),
                l.ativo(), anonimizado, l.criadoEm(), h);
    }

    /**
     * Anonimiza o cadastro: nome, documento, telefone e e-mail são removidos e o cadastro fica inativo. As vendas e os
     * títulos continuam ligados ao registro, que não identifica mais ninguém (valores e datas seguem pelo prazo
     * legal). Recusa com 409 {@code CLIENTE_COM_FIADO_ABERTO} se há saldo em aberto. Idempotente. {@code origem}
     * explica o motivo na auditoria sem dados pessoais (ex.: {@code solicitacao=<id>}).
     */
    @Transactional
    public boolean anonimizar(UUID lojaId, UUID operadorId, UUID clienteId, String origem) {
        Boolean ja = jdbc.sql("select anonimizado_em is not null from cliente where id = :id and loja_id = :l for update")
                .param("id", clienteId).param("l", lojaId).query(Boolean.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "CLIENTE_NAO_ENCONTRADO",
                        "Cliente não encontrado nesta loja."));
        if (ja) {
            return false;
        }
        SituacaoFiado fiado = contas.situacaoFiado(lojaId, clienteId);
        if (fiado.bloqueado()) {
            throw new NegocioException(HttpStatus.CONFLICT, "CLIENTE_COM_FIADO_ABERTO",
                    "O cliente tem fiado em aberto (" + fiado.saldoEmAberto().toPlainString()
                            + "). Quite o saldo antes de anonimizar o cadastro.");
        }
        jdbc.sql("""
                update cliente set nome = 'Cliente anonimizado', nome_normalizado = 'cliente anonimizado', documento = null,
                                   telefone = null, email = null, ativo = false, anonimizado_em = now(),
                                   anonimizado_por = :u, atualizado_por = :u, atualizado_em = now()
                where id = :id and loja_id = :l
                """).param("u", operadorId).param("id", clienteId).param("l", lojaId).update();
        auditoria.registrar(lojaId, operadorId, "CLIENTE_ANONIMIZADO", "CLIENTE", clienteId.toString(), origem);
        return true;
    }

    /** Clientes sem venda nem alteração desde {@code corte}, sem fiado em aberto e ainda não anonimizados. */
    @Transactional(readOnly = true)
    public List<UUID> elegiveisParaAnonimizacao(UUID lojaId, OffsetDateTime corte) {
        return jdbc.sql("""
                select c.id from cliente c
                where c.loja_id = :l and c.anonimizado_em is null
                  and coalesce(c.atualizado_em, c.criado_em) < :corte
                  and coalesce((select max(v.criado_em) from venda v where v.loja_id = c.loja_id and v.cliente_id = c.id),
                               c.criado_em) < :corte
                order by c.criado_em, c.id
                """).param("l", lojaId).param("corte", corte).query(UUID.class).list().stream()
                .filter(id -> !contas.situacaoFiado(lojaId, id).bloqueado()).toList();
    }

    // ---------- uso pelo PDV ----------

    /**
     * Confirma que o cadastro é válido para identificar uma venda: existe na loja e está ativo. O bloqueio por
     * saldo de fiado em aberto é conferido por {@link ContaReceberService#exigirFiadoLiberado}.
     */
    @Transactional
    public void exigirCadastroValido(UUID lojaId, UUID clienteId) {
        Boolean ativo = jdbc.sql("select ativo from cliente where id = :id and loja_id = :l for share")
                .param("id", clienteId).param("l", lojaId).query(Boolean.class).optional().orElse(null);
        if (ativo == null) {
            throw new NegocioException(HttpStatus.CONFLICT, "CLIENTE_INVALIDO",
                    "O cliente não tem cadastro válido nesta loja. Cadastre-o antes de concluir a venda.");
        }
        if (!ativo) {
            throw new NegocioException(HttpStatus.CONFLICT, "CLIENTE_INATIVO",
                    "O cadastro do cliente está inativo. Reative-o antes de concluir a venda.");
        }
    }

    // ---------- apoio ----------

    private void existir(UUID lojaId, UUID clienteId) {
        Integer n = jdbc.sql("select count(*) from cliente where id = :id and loja_id = :l")
                .param("id", clienteId).param("l", lojaId).query(Integer.class).single();
        if (n == 0) {
            throw new NegocioException(HttpStatus.NOT_FOUND, "CLIENTE_NAO_ENCONTRADO", "Cliente não encontrado nesta loja.");
        }
    }

    private Cliente visao(SessaoUsuario ator, Linha l) {
        boolean completo = ator.permissoes().contains(Permissao.CLIENTE_GERENCIAR);
        return new Cliente(l.id(), l.nome(), completo ? l.documento() : mascara(l.documento()), !completo,
                completo ? l.telefone() : null, completo ? l.email() : null, l.ativo(), l.criadoEm(), l.atualizadoEm());
    }

    private UUID buscarDuplicado(UUID lojaId, UUID proprioId, String nomeNorm, String documento, String telefone) {
        return jdbc.sql("""
                select id from cliente where loja_id = :l and (cast(:self as uuid) is null or id <> :self)
                  and (documento = :d or (cast(:t as varchar) is not null and telefone = :t and nome_normalizado = :nn))
                order by criado_em, id limit 1
                """).param("l", lojaId).param("self", proprioId).param("d", documento).param("t", telefone)
                .param("nn", nomeNorm).query(UUID.class).optional().orElse(null);
    }

    private void conferirDuplicidade(UUID lojaId, UUID proprioId, String nome, String documento, String telefone) {
        UUID dup = buscarDuplicado(lojaId, proprioId, normalizar(nome), documento, telefone);
        if (dup != null) {
            throw duplicado(dup);
        }
    }

    /**
     * Violação de unicidade pega no insert/update: o PostgreSQL já abortou a transação do pedido (25P02 em qualquer
     * comando seguinte), então o cadastro existente é lido em transação própria. A violação só é sinalizada depois que a
     * outra transação confirmou, de modo que o cadastro concorrente já é visível.
     */
    private NegocioException duplicadoAposConflito(UUID lojaId, UUID proprioId, String nome, String documento, String telefone) {
        UUID existente = consultaIndependente.execute(
                status -> buscarDuplicado(lojaId, proprioId, normalizar(nome), documento, telefone));
        return duplicado(existente);
    }

    private static NegocioException duplicado(UUID existente) {
        return new NegocioException(HttpStatus.CONFLICT, "CLIENTE_DUPLICADO",
                "Já existe um cliente com este documento (ou com o mesmo nome e telefone): cadastro " + existente
                        + ". Use o cadastro existente.");
    }

    static String normalizar(String texto) {
        String semAcento = Normalizer.normalize(texto == null ? "" : texto, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        return semAcento.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    static String nomeValido(String nome) {
        String n = nome == null ? "" : nome.trim().replaceAll("\\s+", " ");
        if (n.length() < 3 || n.length() > 120) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "NOME_INVALIDO", "Informe o nome do cliente (3 a 120 caracteres).");
        }
        return n;
    }

    static String telefoneValido(String telefone) {
        if (telefone == null || telefone.isBlank()) {
            return null;
        }
        String d = telefone.replaceAll("\\D", "");
        if (d.length() < 10 || d.length() > 15) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TELEFONE_INVALIDO",
                    "O telefone deve ter de 10 a 15 dígitos, com DDD.");
        }
        return d;
    }

    static String emailValido(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        String e = email.trim();
        if (e.length() > 160 || !e.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "EMAIL_INVALIDO", "Informe um e-mail válido.");
        }
        return e;
    }

    /** CPF (11) ou CNPJ (14) com dígitos verificadores corretos; devolve só os dígitos. */
    static String documentoValido(String documento) {
        String d = documento == null ? "" : documento.replaceAll("\\D", "");
        boolean ok = (d.length() == 11 && cpfValido(d)) || (d.length() == 14 && cnpjValido(d));
        if (!ok) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DOCUMENTO_INVALIDO",
                    "Informe um CPF ou CNPJ válido (somente números ou com a pontuação usual).");
        }
        return d;
    }

    private static boolean cpfValido(String d) {
        if (d.chars().distinct().count() == 1) {
            return false;
        }
        return digito(d, 9, 10) == d.charAt(9) - '0' && digito(d, 10, 11) == d.charAt(10) - '0';
    }

    private static int digito(String d, int n, int pesoInicial) {
        int soma = 0;
        for (int i = 0; i < n; i++) {
            soma += (d.charAt(i) - '0') * (pesoInicial - i);
        }
        int r = (soma * 10) % 11;
        return r == 10 ? 0 : r;
    }

    private static boolean cnpjValido(String d) {
        if (d.chars().distinct().count() == 1) {
            return false;
        }
        int[] p1 = {5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2};
        int[] p2 = {6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2};
        return dvCnpj(d, p1) == d.charAt(12) - '0' && dvCnpj(d, p2) == d.charAt(13) - '0';
    }

    private static int dvCnpj(String d, int[] pesos) {
        int soma = 0;
        for (int i = 0; i < pesos.length; i++) {
            soma += (d.charAt(i) - '0') * pesos[i];
        }
        int r = soma % 11;
        return r < 2 ? 0 : 11 - r;
    }

    /** Documento mascarado: só os 2 últimos dígitos aparecem (ex.: ***.***.***-09). */
    static String mascara(String documento) {
        if (documento == null || documento.length() < 4) {
            return "***";
        }
        String fim = documento.substring(documento.length() - 2);
        return documento.length() == 11 ? "***.***.***-" + fim : "**.***.***/****-" + fim;
    }
}
