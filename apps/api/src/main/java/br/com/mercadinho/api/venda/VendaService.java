package br.com.mercadinho.api.venda;

import br.com.mercadinho.api.acesso.LoginService;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.caixa.CaixaService;
import br.com.mercadinho.api.catalogo.PromocaoMotor;
import br.com.mercadinho.api.catalogo.PromocaoService;
import br.com.mercadinho.api.catalogo.PromocaoService.AplicacaoRegistrada;
import br.com.mercadinho.api.catalogo.Unidade;
import br.com.mercadinho.api.cliente.ClienteService;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.configuracao.ConfiguracaoService;
import br.com.mercadinho.api.maquininha.MaquininhaService;
import br.com.mercadinho.api.contingencia.ContingenciaService;
import br.com.mercadinho.api.estoque.LoteService;
import br.com.mercadinho.api.financeiro.ContaReceberService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Finalização da venda do PDV. Numa única transação a API grava a venda, os itens (com preço, descrição e unidade
 * da hora da venda), os pagamentos, o troco, a baixa de estoque (um movimento VENDA por item), o dinheiro líquido
 * no numerário do turno e a auditoria; qualquer falha desfaz tudo.
 *
 * <p><b>Reenvio:</b> a {@code chaveOperacao} é gerada pelo cliente uma vez por venda. Repetir a mesma chave com o
 * mesmo conteúdo devolve a venda original, sem nova cobrança, baixa de estoque ou comprovante; com outro conteúdo,
 * é recusado. Pagamentos em cartão ou Pix carregam a referência da transação externa, única por loja e meio:
 * após um timeout, a venda é localizada por ela e nunca se cria uma segunda.
 *
 * <p><b>Última unidade:</b> a baixa é uma atualização condicional do saldo no banco, então vendas simultâneas do
 * mesmo produto são serializadas pela linha do saldo. A política aprovada para o piloto permite saldo negativo; com
 * `mercadinho.estoque.permitir-saldo-negativo=false` só vence quem encontra saldo suficiente.
 *
 * <p><b>Cliente e fiado (CLI-01):</b> a venda pode identificar um cliente cadastrado e ativo da loja
 * (`clienteId`); com a identificação, qualquer saldo de fiado em aberto bloqueia a venda (409
 * CLIENTE_BLOQUEADO_FIADO), seja qual for o meio de pagamento, sob o bloqueio do cliente que serializa vendas
 * simultâneas. O fiado é a parte do total que fica a prazo (15 ou 30 dias); gera o título na mesma transação, sem
 * entrar no caixa nem em venda_pagamento. Sem cadastro válido não há fiado. A venda de contingência (sem rede) não
 * aceita cliente nem fiado, porque o saldo não pode ser verificado.
 */
@Service
public class VendaService {

    public enum Meio { DINHEIRO, CARTAO_DEBITO, CARTAO_CREDITO, PIX }

    /** Credenciais do gerente ou supervisor presente que aprova o desconto; usadas só na validação, nunca gravadas. */
    public record AprovacaoDesconto(String email, String senha) {
        @Override
        public String toString() {
            return "AprovacaoDesconto[***]";
        }
    }

    /**
     * Venda concluída sem rede no PDV e enviada na reconexão (PDV-04). `realizadaEm` é o horário do terminal,
     * só informativo. A API reconfere a política vigente, o terminal e o meio de pagamento ao receber.
     */
    public record Contingencia(OffsetDateTime realizadaEm) {
    }

    /**
     * Identificação obrigatória por valor (política da loja): venda de total igual ou acima do valor mínimo exige
     * cliente identificado. Sem rede o cliente não pode ser verificado, então a venda em contingência acima do valor é
     * recusada (o PDV orienta a esperar a conexão).
     */
    private void exigirIdentificacaoPorValor(UUID lojaId, UUID clienteId, BigDecimal total, boolean contingencia) {
        BigDecimal minimo = configuracao.identificacaoValorMinimo(lojaId);
        if (minimo == null || clienteId != null || total.compareTo(minimo) < 0) {
            return;
        }
        String valor = "R$ " + String.format(java.util.Locale.forLanguageTag("pt-BR"), "%,.2f", minimo);
        if (contingencia) {
            throw new NegocioException(HttpStatus.CONFLICT, "CONTINGENCIA_CLIENTE_NAO_PERMITIDO",
                    "Vendas a partir de " + valor + " exigem cliente identificado, e sem conexão o cadastro não pode ser verificado.");
        }
        throw new NegocioException(HttpStatus.BAD_REQUEST, "CLIENTE_OBRIGATORIO_POR_VALOR",
                "Vendas a partir de " + valor + " exigem cliente identificado.");
    }

    /** Parte do total a prazo: valor e prazo em dias (15 ou 30; nulo usa o padrão da loja). Exige cliente identificado. */
    public record Fiado(BigDecimal valor, Integer prazoDias) {
    }

    /**
     * O campo desconto é o desconto manual do item (exige autorização). precoEsperado é o preço de tabela que o PDV
     * exibiu; descontoPromocionalEsperado, o desconto de promoção que o PDV aplicou: se a API calcular outro valor, a
     * venda é recusada (409 PROMOCAO_ALTERADA) em vez de cobrar diferente do que o cliente viu. Nulo não confere.
     */
    public record ItemVenda(UUID produtoId, BigDecimal quantidade, BigDecimal desconto, BigDecimal precoEsperado,
                            BigDecimal descontoPromocionalEsperado) {
        public ItemVenda(UUID produtoId, BigDecimal quantidade, BigDecimal desconto, BigDecimal precoEsperado) {
            this(produtoId, quantidade, desconto, precoEsperado, null);
        }
    }

    public record PagamentoVenda(Meio meio, BigDecimal valor, String referenciaExterna) {
    }

    /**
     * precoUnitario é o preço de tabela da hora da venda; desconto é o desconto total da linha (promocional mais
     * manual), descontoPromocional a parte vinda de promoções e promocoes as regras aplicadas, na ordem, como
     * estavam na hora da venda.
     */
    public record ItemRegistrado(UUID id, UUID produtoId, String sku, String descricao, Unidade unidade,
                                 BigDecimal quantidade, BigDecimal precoUnitario, BigDecimal desconto,
                                 BigDecimal total, BigDecimal descontoPromocional, List<AplicacaoRegistrada> promocoes) {
    }

    private record ItemLinha(UUID vendaId, UUID id, UUID produtoId, String sku, String descricao, Unidade unidade,
                             BigDecimal quantidade, BigDecimal precoUnitario, BigDecimal desconto, BigDecimal total,
                             BigDecimal descontoPromocional) {
    }

    public record PagamentoRegistrado(UUID id, Meio meio, BigDecimal valor, String referenciaExterna) {
    }

    public record Venda(UUID id, long numero, UUID turnoId, UUID operadorId, String status, BigDecimal subtotal,
                        BigDecimal descontoTotal, UUID descontoAprovadorId, BigDecimal total, BigDecimal totalPago, BigDecimal troco,
                        OffsetDateTime criadoEm, String origem, OffsetDateTime realizadaEm,
                        List<ItemRegistrado> itens, List<PagamentoRegistrado> pagamentos, UUID clienteId, BigDecimal fiado,
                        BigDecimal descontoPromocional) {
    }

    /** `repetido` é verdadeiro quando a chave já tinha uma venda concluída (reenvio): nada novo foi gravado. */
    public record ResultadoVenda(Venda venda, boolean repetido) {
    }

    private record PagamentoLinha(UUID vendaId, UUID id, Meio meio, BigDecimal valor, String referenciaExterna) {
    }

    private record VendaLinha(UUID id, long numero, UUID turnoId, UUID operadorId, String status, BigDecimal subtotal,
                              BigDecimal descontoTotal, UUID descontoAprovadorId, BigDecimal total, BigDecimal totalPago, BigDecimal troco,
                              OffsetDateTime criadoEm, String impressao, String origem, OffsetDateTime realizadaEm,
                              UUID clienteId, BigDecimal fiado, BigDecimal descontoPromocional) {
    }

    private record ProdutoLinha(UUID id, String sku, String descricao, Unidade unidade, BigDecimal precoAtual,
                                boolean ativo) {
    }

    private record RefLinha(UUID vendaId, long numero) {
    }

    static final int MAX_ITENS = 200;
    static final int MAX_PAGAMENTOS = 10;
    private static final BigDecimal MAX_QUANTIDADE = new BigDecimal("99999999999.999");
    private static final BigDecimal MAX_VALOR = new BigDecimal("9999999999.99");
    private static final int LIMITE_PADRAO = 50;
    private static final int LIMITE_MAXIMO = 200;

    private static final String SELECT_VENDA = """
            select id, numero, turno_id, operador_id, status, subtotal, desconto_total, desconto_aprovador_id, total, total_pago, troco,
                   criado_em, impressao, origem, realizada_em, cliente_id, desconto_promocional,
                   coalesce((select sum(c.valor_bruto) from conta_receber c where c.venda_id = venda.id
                             and c.loja_id = venda.loja_id and c.origem = 'FIADO'), 0) as fiado
            from venda
            """;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final CaixaService caixa;
    private final LoginService login;
    private final ConfiguracaoService configuracao;
    private final LoteService lotes;
    private final ContingenciaService contingencia;
    private final ClienteService clientes;
    private final ContaReceberService contas;
    private final PromocaoService promocoes;
    private final MaquininhaService maquininha;
    private final boolean permitirSaldoNegativo;

    public VendaService(JdbcClient jdbc, AuditoriaService auditoria, CaixaService caixa, LoginService login,
                        ConfiguracaoService configuracao, LoteService lotes, ContingenciaService contingencia,
                        ClienteService clientes, ContaReceberService contas, PromocaoService promocoes,
                        MaquininhaService maquininha,
                        @Value("${mercadinho.estoque.permitir-saldo-negativo:true}") boolean permitirSaldoNegativo) {
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.caixa = caixa;
        this.login = login;
        this.configuracao = configuracao;
        this.lotes = lotes;
        this.contingencia = contingencia;
        this.clientes = clientes;
        this.contas = contas;
        this.promocoes = promocoes;
        this.maquininha = maquininha;
        this.permitirSaldoNegativo = permitirSaldoNegativo;
    }

    public boolean permitirSaldoNegativo() {
        return permitirSaldoNegativo;
    }

    // ---------- finalização ----------

    @Transactional
    public ResultadoVenda finalizar(SessaoUsuario ator, String chave, UUID turnoId, List<ItemVenda> pedidos,
                                    List<PagamentoVenda> pagamentosPedidos, AprovacaoDesconto aprovacao) {
        return finalizar(ator, chave, turnoId, pedidos, pagamentosPedidos, aprovacao, null, null, null);
    }

    @Transactional
    public ResultadoVenda finalizar(SessaoUsuario ator, String chave, UUID turnoId, List<ItemVenda> pedidos,
                                    List<PagamentoVenda> pagamentosPedidos, AprovacaoDesconto aprovacao,
                                    Contingencia origemContingencia) {
        return finalizar(ator, chave, turnoId, pedidos, pagamentosPedidos, aprovacao, origemContingencia, null, null);
    }

    @Transactional
    public ResultadoVenda finalizar(SessaoUsuario ator, String chave, UUID turnoId, List<ItemVenda> pedidos,
                                    List<PagamentoVenda> pagamentosPedidos, AprovacaoDesconto aprovacao,
                                    Contingencia origemContingencia, UUID clienteId, Fiado fiadoPedido) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave == null ? "" : chave.trim();
        if (chaveNorm.isEmpty() || chaveNorm.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave da operação (até 80 caracteres), gerada uma vez por venda.");
        }
        if (turnoId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TURNO_INVALIDO", "Informe o turno de caixa da venda.");
        }
        if (pedidos == null || pedidos.isEmpty() || pedidos.size() > MAX_ITENS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS", "Informe de 1 a " + MAX_ITENS + " itens.");
        }
        if (pagamentosPedidos == null) {
            pagamentosPedidos = List.of();
        }
        if ((pagamentosPedidos.isEmpty() && fiadoPedido == null) || pagamentosPedidos.size() > MAX_PAGAMENTOS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PAGAMENTOS_INVALIDOS",
                    "Informe de 1 a " + MAX_PAGAMENTOS + " pagamentos.");
        }
        List<ItemVenda> itens = pedidos.stream().map(VendaService::normalizar).toList();
        List<PagamentoVenda> pagamentos = pagamentosPedidos.stream().map(VendaService::normalizar).toList();
        Fiado fiado = normalizar(fiadoPedido);
        if (fiado != null && clienteId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CLIENTE_OBRIGATORIO",
                    "O fiado exige um cliente identificado e com cadastro válido.");
        }
        if (origemContingencia != null && (clienteId != null || fiado != null)) {
            throw new NegocioException(HttpStatus.CONFLICT, "CONTINGENCIA_CLIENTE_NAO_PERMITIDO",
                    "Sem conexão não é possível identificar cliente nem vender a prazo: o saldo de fiado não pode ser verificado.");
        }
        boolean comDesconto = itens.stream().anyMatch(i -> i.desconto().signum() > 0);
        String impressao = impressao(turnoId, itens, pagamentos, clienteId, fiado);

        // Reenvio comum (inclusive depois de timeout): devolve a venda original sem tocar em mais nada.
        VendaLinha existente = porChave(lojaId, chaveNorm);
        if (existente != null) {
            return reenvio(lojaId, existente, impressao);
        }

        // Cliente identificado: o bloqueio por cliente serializa vendas e estornos do mesmo cliente (ordem: cliente e
        // depois turno, a mesma do estorno de fiado). Reconfere a chave após a espera, para o reenvio não ser bloqueado.
        if (clienteId != null) {
            contas.bloquearCliente(lojaId, clienteId);
            existente = porChave(lojaId, chaveNorm);
            if (existente != null) {
                return reenvio(lojaId, existente, impressao);
            }
            clientes.exigirCadastroValido(lojaId, clienteId);
            contas.exigirFiadoLiberado(lojaId, clienteId);
        }

        // O turno é travado antes de qualquer lançamento: vendas e movimentos do mesmo turno são serializados.
        caixa.travarTurnoParaVenda(ator, turnoId);
        existente = porChave(lojaId, chaveNorm); // outra requisição com a mesma chave pode ter concluído enquanto esperávamos
        if (existente != null) {
            return reenvio(lojaId, existente, impressao);
        }
        Integer versaoContingencia = origemContingencia == null ? null
                : conferirContingencia(lojaId, turnoId, origemContingencia, itens, pagamentos);
        conferirReferencias(lojaId, pagamentos);
        for (PagamentoVenda pg : pagamentos) {
            if (!configuracao.meioAtivo(lojaId, pg.meio().name())) {
                throw new NegocioException(HttpStatus.CONFLICT, "MEIO_PAGAMENTO_INATIVO",
                        "O meio de pagamento " + pg.meio() + " não está habilitado nesta loja.");
            }
        }

        // Preços e dados do catálogo no momento da venda; ficam copiados nos itens.
        Map<UUID, ProdutoLinha> produtos = new LinkedHashMap<>();
        for (ItemVenda i : itens) {
            produtos.computeIfAbsent(i.produtoId(), id -> jdbc.sql("""
                    select id, sku, descricao, unidade, preco_atual, ativo from produto where id = :id and loja_id = :l
                    """).param("id", id).param("l", lojaId).query(ProdutoLinha.class).optional()
                    .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "PRODUTO_NAO_ENCONTRADO",
                            "Produto do item não encontrado nesta loja.")));
        }
        // Promoções vigentes no instante da venda: agora, ou o horário em que a venda foi concluída sem rede.
        OffsetDateTime instante = origemContingencia == null ? OffsetDateTime.now() : origemContingencia.realizadaEm();
        Map<UUID, List<PromocaoMotor.Regra>> regras = promocoes.regrasVigentes(lojaId, produtos.keySet(), instante);
        Map<UUID, List<PromocaoMotor.Aplicada>> aplicadasPorItem = new LinkedHashMap<>();
        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal descontoTotal = BigDecimal.ZERO;
        BigDecimal descontoManualTotal = BigDecimal.ZERO;
        BigDecimal descontoPromocionalTotal = BigDecimal.ZERO;
        List<ItemRegistrado> linhas = new ArrayList<>();
        for (ItemVenda i : itens) {
            ProdutoLinha p = produtos.get(i.produtoId());
            if (!p.ativo()) {
                throw new NegocioException(HttpStatus.CONFLICT, "PRODUTO_INATIVO",
                        "O produto " + p.sku() + " está inativo e não pode ser vendido.");
            }
            if (p.unidade().inteira() && i.quantidade().stripTrailingZeros().scale() > 0) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                        "Produtos em " + p.unidade() + " aceitam apenas quantidade inteira.");
            }
            if (i.precoEsperado() != null && i.precoEsperado().compareTo(p.precoAtual()) != 0) {
                throw new NegocioException(HttpStatus.CONFLICT, "PRECO_ALTERADO", "O preço de " + p.sku() + " mudou para "
                        + p.precoAtual().toPlainString() + ". Atualize o carrinho e confirme de novo.");
            }
            PromocaoMotor.Resultado promo = PromocaoMotor.avaliar(p.precoAtual(), i.quantidade(),
                    regras.getOrDefault(p.id(), List.of()), instante);
            if (i.descontoPromocionalEsperado() != null && i.descontoPromocionalEsperado().compareTo(promo.desconto()) != 0) {
                throw new NegocioException(HttpStatus.CONFLICT, "PROMOCAO_ALTERADA", "A promoção de " + p.sku()
                        + " não é mais a que o PDV aplicou: o desconto promocional agora é " + promo.desconto().toPlainString()
                        + ". Atualize as promoções e confirme de novo.");
            }
            BigDecimal bruto = promo.bruto();
            BigDecimal aposPromocao = bruto.subtract(promo.desconto());
            if (i.desconto().compareTo(aposPromocao) > 0) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "DESCONTO_INVALIDO",
                        "O desconto de " + p.sku() + " não pode passar do valor do item após as promoções ("
                                + aposPromocao.toPlainString() + ").");
            }
            BigDecimal descontoLinha = promo.desconto().add(i.desconto());
            subtotal = subtotal.add(bruto);
            descontoTotal = descontoTotal.add(descontoLinha);
            descontoManualTotal = descontoManualTotal.add(i.desconto());
            descontoPromocionalTotal = descontoPromocionalTotal.add(promo.desconto());
            ItemRegistrado linha = new ItemRegistrado(UUID.randomUUID(), p.id(), p.sku(), p.descricao(), p.unidade(),
                    i.quantidade(), p.precoAtual(), descontoLinha, bruto.subtract(descontoLinha), promo.desconto(), List.of());
            aplicadasPorItem.put(linha.id(), promo.aplicadas());
            linhas.add(linha);
        }
        BigDecimal total = subtotal.subtract(descontoTotal);
        if (total.signum() <= 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TOTAL_INVALIDO", "O total da venda deve ser maior que zero.");
        }
        // Só o desconto manual precisa de aprovação: o promocional foi autorizado ao cadastrar a promoção.
        exigirIdentificacaoPorValor(lojaId, clienteId, total, origemContingencia != null);
        UUID aprovadorId = comDesconto ? aprovadorDoDesconto(ator, aprovacao, lojaId, subtotal, descontoManualTotal) : null;

        // Pagamento: cartão e Pix já vêm confirmados e somam no máximo o total; o dinheiro completa o resto e gera troco.
        BigDecimal naoDinheiro = BigDecimal.ZERO;
        BigDecimal dinheiroRecebido = BigDecimal.ZERO;
        for (PagamentoVenda pg : pagamentos) {
            if (pg.meio() == Meio.DINHEIRO) {
                dinheiroRecebido = dinheiroRecebido.add(pg.valor());
            } else {
                naoDinheiro = naoDinheiro.add(pg.valor());
            }
        }
        BigDecimal valorFiado = fiado == null ? BigDecimal.ZERO : fiado.valor();
        BigDecimal coberto = naoDinheiro.add(valorFiado);
        if (coberto.compareTo(total) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PAGAMENTO_EXCEDE_TOTAL",
                    "Cartão, Pix e fiado somam " + coberto.toPlainString() + ", acima do total de " + total.toPlainString()
                            + ". Só o dinheiro admite troco.");
        }
        BigDecimal dinheiroDevido = total.subtract(coberto);
        if (dinheiroRecebido.compareTo(dinheiroDevido) < 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PAGAMENTO_INSUFICIENTE", "Os pagamentos somam "
                    + coberto.add(dinheiroRecebido).toPlainString() + ", abaixo do total de " + total.toPlainString() + ".");
        }
        BigDecimal troco = dinheiroRecebido.subtract(dinheiroDevido);
        if (dinheiroDevido.signum() == 0 && dinheiroRecebido.signum() > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DINHEIRO_EXCEDENTE",
                    "O dinheiro informado não é necessário: o total já está coberto pelos demais pagamentos.");
        }
        BigDecimal totalPago = total.add(troco);

        UUID vendaId = UUID.randomUUID();
        UUID movimentoId = dinheiroDevido.signum() > 0 ? UUID.randomUUID() : null;
        long numero = proximoNumero(lojaId);
        int criado = jdbc.sql("""
                insert into venda (id, loja_id, numero, chave_operacao, impressao, turno_id, operador_id, subtotal,
                                   desconto_total, desconto_promocional, total, total_pago, troco, caixa_movimento_id,
                                   desconto_aprovador_id, origem, realizada_em, politica_contingencia_versao, cliente_id)
                values (:id, :l, :n, :chave, :imp, :t, :op, :sub, :desc, :descPromo, :tot, :pago, :troco, :mov, :aprov,
                        :origem, :realizada, :versaoCont, :cliente)
                on conflict (loja_id, chave_operacao) do nothing
                """)
                .param("id", vendaId).param("l", lojaId).param("n", numero).param("chave", chaveNorm).param("imp", impressao)
                .param("t", turnoId).param("op", ator.usuarioId()).param("sub", subtotal).param("desc", descontoTotal)
                .param("descPromo", descontoPromocionalTotal).param("tot", total).param("pago", totalPago).param("troco", troco).param("mov", movimentoId)
                .param("aprov", aprovadorId).param("origem", origemContingencia == null ? "ONLINE" : "CONTINGENCIA")
                .param("realizada", origemContingencia == null ? null : origemContingencia.realizadaEm())
                .param("versaoCont", versaoContingencia).param("cliente", clienteId).update();
        if (criado == 0) {
            return reenvio(lojaId, porChave(lojaId, chaveNorm), impressao);
        }

        for (ItemRegistrado i : linhas) {
            jdbc.sql("""
                    insert into venda_item (id, loja_id, venda_id, produto_id, sku, descricao, unidade, quantidade,
                                            preco_unitario, desconto, desconto_promocional, total)
                    values (:id, :l, :v, :p, :sku, :desc, :un, :q, :preco, :dsc, :dscPromo, :tot)
                    """)
                    .param("id", i.id()).param("l", lojaId).param("v", vendaId).param("p", i.produtoId())
                    .param("sku", i.sku()).param("desc", i.descricao()).param("un", i.unidade().name())
                    .param("q", i.quantidade()).param("preco", i.precoUnitario()).param("dsc", i.desconto())
                    .param("dscPromo", i.descontoPromocional()).param("tot", i.total()).update();
            promocoes.gravarAplicacoes(lojaId, i.id(), aplicadasPorItem.get(i.id()));
        }
        baixarEstoque(ator, lojaId, produtos, linhas);
        if (movimentoId != null) {
            caixa.lancarVenda(lojaId, ator.usuarioId(), turnoId, movimentoId, vendaId, numero, dinheiroDevido);
        }
        for (PagamentoVenda pg : pagamentos) {
            try {
                jdbc.sql("""
                        insert into venda_pagamento (id, loja_id, venda_id, meio, valor, referencia_externa)
                        values (:id, :l, :v, :meio, :valor, :ref)
                        """)
                        .param("id", UUID.randomUUID()).param("l", lojaId).param("v", vendaId).param("meio", pg.meio().name())
                        .param("valor", pg.valor()).param("ref", pg.referenciaExterna()).update();
            } catch (DuplicateKeyException e) {
                throw new NegocioException(HttpStatus.CONFLICT, "REFERENCIA_PAGAMENTO_JA_REGISTRADA",
                        "Esta transação de pagamento já está registrada em uma venda desta loja.");
            }
        }
        // Cartão da maquininha integrada (PDV-05): a aprovação do terminal liga-se a esta venda, com o valor exato e uma
        // única vez; cartão sem transação integrada é registro manual e só passa autorizado e sem tentativa em aberto.
        maquininha.vincularAVenda(ator, turnoId, vendaId, origemContingencia != null, pagamentos.stream()
                .filter(pg -> pg.meio() != Meio.DINHEIRO && pg.meio() != Meio.PIX && pg.referenciaExterna() != null)
                .map(pg -> new MaquininhaService.PagamentoCartao(pg.meio(), pg.valor(), pg.referenciaExterna())).toList());
        if (fiado != null) {
            // Título de fiado na mesma transação: sob o bloqueio do cliente já tomado, recusa o que passar do total.
            contas.gerarFiado(ator, vendaId, clienteId, "venda-fiado-" + vendaId, fiado.valor(), fiado.prazoDias());
        }
        auditoria.registrar(lojaId, ator.usuarioId(), "VENDA_CONCLUIDA", "VENDA", vendaId.toString(),
                "numero=" + numero + " turno=" + turnoId + " itens=" + linhas.size() + " total=" + total.toPlainString()
                        + " desconto=" + descontoTotal.toPlainString()
                        + (descontoPromocionalTotal.signum() > 0 ? " descontoPromocional=" + descontoPromocionalTotal.toPlainString() : "")
                        + " troco=" + troco.toPlainString()
                        + (aprovadorId == null ? "" : " aprovador=" + aprovadorId)
                        + (clienteId == null ? "" : " cliente=" + clienteId)
                        + (fiado == null ? "" : " fiado=" + fiado.valor().toPlainString())
                        + (origemContingencia == null ? "" : " contingencia=v" + versaoContingencia
                                + " realizadaEm=" + origemContingencia.realizadaEm()));
        if (aprovadorId != null) {
            auditoria.registrar(lojaId, aprovadorId, "DESCONTO_APROVADO", "VENDA", vendaId.toString(),
                    "desconto=" + descontoManualTotal.toPlainString() + " operador=" + ator.usuarioId());
        }
        return new ResultadoVenda(obter(lojaId, vendaId), false);
    }

    /**
     * Venda de contingência (PDV-04): só vale com a política vigente da loja, no terminal do turno e no meio
     * permitido. Fiado e cliente identificado não existem aqui por construção (o contrato não os aceita), e
     * desconto exige o gerente presente, que não está disponível sem rede. Devolve a versão da política aplicada.
     */
    private int conferirContingencia(UUID lojaId, UUID turnoId, Contingencia c, List<ItemVenda> itens,
                                     List<PagamentoVenda> pagamentos) {
        if (c.realizadaEm() == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CONTINGENCIA_DATA_INVALIDA",
                    "Informe quando a venda foi concluída sem rede.");
        }
        if (itens.stream().anyMatch(i -> i.desconto().signum() > 0)) {
            throw new NegocioException(HttpStatus.CONFLICT, "CONTINGENCIA_DESCONTO_NAO_PERMITIDO",
                    "Desconto exige a aprovação presencial do gerente e não vale em contingência.");
        }
        record TurnoRef(String terminal, OffsetDateTime abertoEm) {
        }
        TurnoRef turno = jdbc.sql("select terminal, aberto_em from turno_caixa where id = :id and loja_id = :l")
                .param("id", turnoId).param("l", lojaId).query(TurnoRef.class).single();
        OffsetDateTime agora = OffsetDateTime.now();
        if (c.realizadaEm().isAfter(agora.plusMinutes(10)) || c.realizadaEm().isBefore(turno.abertoEm().minusMinutes(10))) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CONTINGENCIA_DATA_INVALIDA",
                    "O horário informado da venda está fora do período do turno. Confira o relógio do terminal.");
        }
        boolean cartaoOuPix = pagamentos.stream().anyMatch(p -> p.meio() != Meio.DINHEIRO);
        return contingencia.exigirVendaPermitida(lojaId, turno.terminal(), cartaoOuPix);
    }

    /**
     * Quem aprova o desconto: o próprio operador, se o perfil permitir; senão o gerente ou supervisor presente,
     * que informa as próprias credenciais (validadas na API, com bloqueio por falhas e auditoria).
     */
    private UUID aprovadorDoDesconto(SessaoUsuario ator, AprovacaoDesconto aprovacao, UUID lojaId, BigDecimal subtotal,
                                     BigDecimal descontoTotal) {
        if (ator.permissoes().contains(Permissao.DESCONTO_APROVAR)) {
            return ator.usuarioId();
        }
        // Alçada da loja: desconto até o percentual configurado do subtotal dispensa o gerente; o operador responde por ele.
        BigDecimal limite = configuracao.politica(lojaId).descontoLimitePercentual();
        if (descontoTotal.multiply(new BigDecimal("100")).compareTo(limite.multiply(subtotal)) <= 0) {
            return ator.usuarioId();
        }
        if (aprovacao == null || aprovacao.email() == null || aprovacao.email().isBlank() || aprovacao.senha() == null) {
            throw new NegocioException(HttpStatus.FORBIDDEN, "DESCONTO_NAO_AUTORIZADO",
                    "Desconto exige a aprovação de um gerente ou supervisor (e-mail e senha dele).");
        }
        return login.aprovar(ator.lojaId(), aprovacao.email(), aprovacao.senha(), Permissao.DESCONTO_APROVAR);
    }

    /**
     * Baixa o estoque por produto em ordem fixa (evita impasse entre vendas). A atualização é condicional: sob
     * concorrência, a linha do saldo é travada e a segunda venda reavalia o saldo já descontado pela primeira.
     */
    private void baixarEstoque(SessaoUsuario ator, UUID lojaId, Map<UUID, ProdutoLinha> produtos, List<ItemRegistrado> linhas) {
        Map<UUID, BigDecimal> totais = new TreeMap<>();
        Map<UUID, List<ItemRegistrado>> porProduto = new TreeMap<>();
        linhas.forEach(i -> {
            totais.merge(i.produtoId(), i.quantidade(), BigDecimal::add);
            porProduto.computeIfAbsent(i.produtoId(), k -> new ArrayList<>()).add(i);
        });
        // Lotes: a saída sai pelo primeiro vencimento e, se a política da loja bloquear, não leva lote vencido
        // (409 ITEM_VENCIDO). Trava o saldo do produto antes de qualquer alteração, na mesma ordem fixa.
        boolean bloquearVencidos = lotes.politica(lojaId).bloquearVencido();
        Map<UUID, List<LoteService.Alocacao>> alocacoes = new java.util.HashMap<>();
        porProduto.forEach((produtoId, itens) -> {
            List<List<LoteService.Alocacao>> porLinha = lotes.alocarSaida(lojaId, produtoId,
                    itens.stream().map(ItemRegistrado::quantidade).toList(), bloquearVencidos);
            for (int k = 0; k < itens.size(); k++) {
                alocacoes.put(itens.get(k).id(), porLinha.get(k));
            }
        });
        totais.forEach((produtoId, qtd) -> {
            int baixou = permitirSaldoNegativo
                    ? jdbc.sql("""
                            insert into estoque_saldo (produto_id, loja_id, quantidade) values (:p, :l, :neg)
                            on conflict (produto_id) do update
                                set quantidade = estoque_saldo.quantidade - :q, atualizado_em = now()
                            """).param("p", produtoId).param("l", lojaId).param("q", qtd).param("neg", qtd.negate()).update()
                    : jdbc.sql("""
                            update estoque_saldo set quantidade = quantidade - :q, atualizado_em = now()
                            where produto_id = :p and loja_id = :l and quantidade >= :q
                            """).param("p", produtoId).param("l", lojaId).param("q", qtd).update();
            if (baixou == 0) {
                BigDecimal disponivel = jdbc.sql("select coalesce((select quantidade from estoque_saldo where produto_id = :p), 0)")
                        .param("p", produtoId).query(BigDecimal.class).single();
                throw new NegocioException(HttpStatus.CONFLICT, "ESTOQUE_INSUFICIENTE", "Estoque insuficiente de "
                        + produtos.get(produtoId).sku() + ": disponível " + disponivel.stripTrailingZeros().toPlainString()
                        + ", pedido " + qtd.stripTrailingZeros().toPlainString() + ".");
            }
        });
        for (ItemRegistrado i : linhas) {
            UUID movimentoId = UUID.randomUUID();
            jdbc.sql("""
                    insert into estoque_movimento (id, loja_id, produto_id, tipo, quantidade, origem_tipo, origem_id, operador_id)
                    values (:id, :l, :p, 'VENDA', :q, 'VENDA_ITEM', :o, :op)
                    """)
                    .param("id", movimentoId).param("l", lojaId).param("p", i.produtoId())
                    .param("q", i.quantidade().negate()).param("o", i.id()).param("op", ator.usuarioId()).update();
            lotes.gravarRazao(lojaId, movimentoId, alocacoes.get(i.id()), -1);
        }
    }

    /** Numeração sequencial do comprovante por loja, na mesma transação da venda (sem buracos se ela falhar). */
    private long proximoNumero(UUID lojaId) {
        return jdbc.sql("""
                insert into venda_contador (loja_id, ultimo) values (:l, 1)
                on conflict (loja_id) do update set ultimo = venda_contador.ultimo + 1
                returning ultimo
                """).param("l", lojaId).query(Long.class).single();
    }

    /** Referência de cartão ou Pix já registrada em outra venda: informa qual, para retomar sem cobrar de novo. */
    private void conferirReferencias(UUID lojaId, List<PagamentoVenda> pagamentos) {
        for (PagamentoVenda pg : pagamentos) {
            if (pg.referenciaExterna() == null) {
                continue;
            }
            RefLinha ref = jdbc.sql("""
                    select v.id as venda_id, v.numero from venda_pagamento p join venda v on v.id = p.venda_id
                    where p.loja_id = :l and p.meio = :m and lower(p.referencia_externa) = lower(:r)
                    """).param("l", lojaId).param("m", pg.meio().name()).param("r", pg.referenciaExterna())
                    .query(RefLinha.class).optional().orElse(null);
            if (ref != null) {
                throw new NegocioException(HttpStatus.CONFLICT, "REFERENCIA_PAGAMENTO_JA_REGISTRADA",
                        "A transação " + pg.referenciaExterna() + " já pertence à venda " + ref.numero() + " (id "
                                + ref.vendaId() + "). Consulte a venda em vez de registrar de novo.");
            }
        }
    }

    /** A chave já existe: mesmo conteúdo devolve o original; conteúdo diferente é conflito de uso da chave. */
    private ResultadoVenda reenvio(UUID lojaId, VendaLinha existente, String impressao) {
        if (!existente.impressao().equals(impressao)) {
            throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                    "Esta chave de operação já foi usada com outro conteúdo.");
        }
        return new ResultadoVenda(obter(lojaId, existente.id()), true);
    }

    private VendaLinha porChave(UUID lojaId, String chave) {
        return jdbc.sql(SELECT_VENDA + " where loja_id = :l and chave_operacao = :c")
                .param("l", lojaId).param("c", chave).query(VendaLinha.class).optional().orElse(null);
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Venda obter(UUID lojaId, UUID id) {
        VendaLinha l = jdbc.sql(SELECT_VENDA + " where id = :id and loja_id = :l")
                .param("id", id).param("l", lojaId).query(VendaLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "VENDA_NAO_ENCONTRADA", "Venda não encontrada."));
        return montar(lojaId, List.of(l)).get(0);
    }

    /**
     * Lista vendas da loja, da mais recente à mais antiga. Com `referenciaPagamento`, localiza a venda pela
     * transação externa (NSU, autorização, txid) após um retorno incerto; lista vazia indica que nada foi
     * registrado e o caso segue para a conciliação (FIN-02, #29).
     */
    @Transactional(readOnly = true)
    public List<Venda> listar(UUID lojaId, UUID turnoId, String referenciaPagamento, Long numero, int limite,
                              int deslocamento) {
        String ref = referenciaPagamento == null || referenciaPagamento.isBlank() ? null : referenciaPagamento.trim();
        return montar(lojaId, jdbc.sql(SELECT_VENDA + """
                 where loja_id = :l and (cast(:t as uuid) is null or turno_id = :t)
                   and (cast(:n as bigint) is null or numero = :n)
                   and (cast(:r as varchar) is null or exists (select 1 from venda_pagamento p
                        where p.venda_id = venda.id and lower(p.referencia_externa) = lower(:r)))
                 order by criado_em desc, id limit :lim offset :off
                """)
                .param("l", lojaId).param("t", turnoId).param("n", numero).param("r", ref).param("lim", limite(limite))
                .param("off", Math.max(deslocamento, 0)).query(VendaLinha.class).list());
    }

    /** Itens, promoções e pagamentos de todas as vendas vêm em uma consulta cada, qualquer que seja a quantidade. */
    private List<Venda> montar(UUID lojaId, List<VendaLinha> vendas) {
        if (vendas.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = vendas.stream().map(VendaLinha::id).toList();
        List<ItemLinha> linhasItens = jdbc.sql("""
                select venda_id, id, produto_id, sku, descricao, unidade, quantidade, preco_unitario, desconto, total,
                       desconto_promocional
                from venda_item where venda_id in (:v) and loja_id = :l order by sku, id
                """).param("v", ids).param("l", lojaId).query(ItemLinha.class).list();
        Map<UUID, List<AplicacaoRegistrada>> aplicacoes = promocoes.aplicacoesDosItens(lojaId,
                linhasItens.stream().map(ItemLinha::id).toList());
        Map<UUID, List<ItemRegistrado>> itens = linhasItens.stream().collect(Collectors.groupingBy(ItemLinha::vendaId,
                Collectors.mapping(i -> new ItemRegistrado(i.id(), i.produtoId(), i.sku(), i.descricao(), i.unidade(),
                        i.quantidade(), i.precoUnitario(), i.desconto(), i.total(), i.descontoPromocional(),
                        aplicacoes.getOrDefault(i.id(), List.of())), Collectors.toList())));
        Map<UUID, List<PagamentoRegistrado>> pagamentos = jdbc.sql("""
                select venda_id, id, meio, valor, referencia_externa from venda_pagamento
                where venda_id in (:v) and loja_id = :l order by meio, id
                """).param("v", ids).param("l", lojaId).query(PagamentoLinha.class).list().stream()
                .collect(Collectors.groupingBy(PagamentoLinha::vendaId, Collectors.mapping(
                        p -> new PagamentoRegistrado(p.id(), p.meio(), p.valor(), p.referenciaExterna()), Collectors.toList())));
        return vendas.stream().map(l -> new Venda(l.id(), l.numero(), l.turnoId(), l.operadorId(), l.status(), l.subtotal(),
                l.descontoTotal(), l.descontoAprovadorId(), l.total(), l.totalPago(), l.troco(), l.criadoEm(), l.origem(),
                l.realizadaEm(), itens.getOrDefault(l.id(), List.of()), pagamentos.getOrDefault(l.id(), List.of()),
                l.clienteId(), l.fiado(), l.descontoPromocional())).toList();
    }

    // ---------- apoio ----------

    private static ItemVenda normalizar(ItemVenda i) {
        if (i == null || i.produtoId() == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS", "Cada item precisa de um produto.");
        }
        BigDecimal q = i.quantidade();
        if (q == null || q.signum() <= 0 || q.stripTrailingZeros().scale() > 3 || q.compareTo(MAX_QUANTIDADE) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                    "A quantidade deve ser maior que zero, com no máximo 3 casas decimais.");
        }
        BigDecimal d = i.desconto() == null ? BigDecimal.ZERO : i.desconto();
        if (d.signum() < 0 || d.stripTrailingZeros().scale() > 2 || d.compareTo(MAX_VALOR) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DESCONTO_INVALIDO",
                    "O desconto não pode ser negativo e aceita no máximo 2 casas decimais.");
        }
        BigDecimal esperado = i.precoEsperado();
        if (esperado != null && (esperado.signum() <= 0 || esperado.stripTrailingZeros().scale() > 2)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PRECO_INVALIDO", "O preço esperado deve ser maior que zero, com até 2 casas.");
        }
        BigDecimal promoEsperada = i.descontoPromocionalEsperado();
        if (promoEsperada != null && (promoEsperada.signum() < 0 || promoEsperada.stripTrailingZeros().scale() > 2
                || promoEsperada.compareTo(MAX_VALOR) > 0)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DESCONTO_INVALIDO",
                    "O desconto promocional esperado não pode ser negativo e aceita no máximo 2 casas decimais.");
        }
        return new ItemVenda(i.produtoId(), q.setScale(3), d.setScale(2), esperado == null ? null : esperado.setScale(2),
                promoEsperada == null ? null : promoEsperada.setScale(2));
    }

    private static Fiado normalizar(Fiado f) {
        if (f == null) {
            return null;
        }
        BigDecimal v = f.valor();
        if (v == null || v.signum() <= 0 || v.stripTrailingZeros().scale() > 2 || v.compareTo(MAX_VALOR) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO",
                    "O valor do fiado deve ser maior que zero, com até 2 casas decimais.");
        }
        if (f.prazoDias() != null && !ConfiguracaoService.PRAZOS_FIADO.contains(f.prazoDias())) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PRAZO_FIADO_INVALIDO", "O prazo do fiado deve ser 15 ou 30 dias.");
        }
        return new Fiado(v.setScale(2), f.prazoDias());
    }

    private static PagamentoVenda normalizar(PagamentoVenda p) {
        if (p == null || p.meio() == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "PAGAMENTOS_INVALIDOS", "Cada pagamento precisa de um meio.");
        }
        BigDecimal v = p.valor();
        if (v == null || v.signum() <= 0 || v.stripTrailingZeros().scale() > 2 || v.compareTo(MAX_VALOR) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO",
                    "O valor do pagamento deve ser maior que zero, com até 2 casas decimais.");
        }
        String ref = p.referenciaExterna() == null ? "" : p.referenciaExterna().trim();
        if (p.meio() == Meio.DINHEIRO) {
            if (!ref.isEmpty()) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "REFERENCIA_INVALIDA", "Pagamento em dinheiro não tem referência externa.");
            }
            return new PagamentoVenda(p.meio(), v.setScale(2), null);
        }
        if (ref.isEmpty() || ref.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "REFERENCIA_INVALIDA",
                    "Cartão e Pix exigem a referência da transação confirmada (até 80 caracteres).");
        }
        return new PagamentoVenda(p.meio(), v.setScale(2), ref);
    }

    /** Resumo estável do conteúdo; a ordem dos itens e dos pagamentos não altera o resultado. */
    private static String impressao(UUID turnoId, List<ItemVenda> itens, List<PagamentoVenda> pagamentos, UUID clienteId,
                                    Fiado fiado) {
        List<String> linhas = new ArrayList<>();
        for (ItemVenda i : itens) {
            linhas.add("I|" + i.produtoId() + "|" + i.quantidade().toPlainString() + "|" + i.desconto().toPlainString()
                    + "|" + (i.precoEsperado() == null ? "" : i.precoEsperado().toPlainString())
                    + (i.descontoPromocionalEsperado() == null ? "" : "|promo=" + i.descontoPromocionalEsperado().toPlainString()));
        }
        for (PagamentoVenda p : pagamentos) {
            linhas.add("P|" + p.meio() + "|" + p.valor().toPlainString() + "|"
                    + (p.referenciaExterna() == null ? "" : p.referenciaExterna().toLowerCase()));
        }
        if (clienteId != null) {
            linhas.add("C|" + clienteId);
        }
        if (fiado != null) {
            linhas.add("F|" + fiado.valor().toPlainString() + "|" + (fiado.prazoDias() == null ? "padrao" : fiado.prazoDias()));
        }
        linhas.sort(Comparator.naturalOrder());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((turnoId + "\n" + String.join("\n", linhas)).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int limite(int limite) {
        return limite <= 0 ? LIMITE_PADRAO : Math.min(limite, LIMITE_MAXIMO);
    }
}
