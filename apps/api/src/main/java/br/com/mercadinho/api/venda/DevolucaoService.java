package br.com.mercadinho.api.venda;

import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.caixa.CaixaService;
import br.com.mercadinho.api.catalogo.PromocaoService;
import br.com.mercadinho.api.catalogo.PromocaoService.AplicacaoRegistrada;
import br.com.mercadinho.api.catalogo.Unidade;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.configuracao.ConfiguracaoService;
import br.com.mercadinho.api.estoque.LoteService;
import br.com.mercadinho.api.financeiro.ContaReceberService;
import br.com.mercadinho.api.financeiro.ContaReceberService.TituloFiado;
import br.com.mercadinho.api.venda.VendaService.Meio;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cancelamento e devolução de vendas (PDV-03). A venda original é imutável: cada evento referencia a venda e o item
 * original, guarda motivo, aprovador, destino físico do item e a restituição por meio de pagamento. Numa única
 * transação a API grava o evento, devolve ao saldo os itens com destino REVENDA (movimento DEVOLUCAO_CLIENTE), lança
 * no numerário do turno o dinheiro restituído e audita; qualquer falha desfaz tudo.
 *
 * <p><b>Elegibilidade:</b> a quantidade devolvida de cada item, somando todos os eventos, nunca passa da vendida. A
 * venda é travada durante o evento, então devoluções simultâneas do mesmo item não passam do elegível. O valor
 * devolvido é proporcional ao total do item (já com desconto) e a última unidade leva o resto do arredondamento: a
 * soma das devoluções de um item nunca passa do total dele.
 *
 * <p><b>Venda com fiado:</b> o valor devolvido abate primeiro o saldo em aberto do título de fiado (cada parcela pela
 * ordem de vencimento) e grava um lançamento de abatimento ligado à devolução; o saldo cai, o bloqueio do cliente
 * segue o novo saldo e o título e a venda originais não mudam. O que passar do saldo é o excedente: só é restituído
 * (pelos meios em que o cliente pagou) se a loja aprovou a política RESTITUIR; sem política, a devolução é recusada
 * sem efeito algum (409 DEVOLUCAO_FIADO_EXCEDENTE_SEM_POLITICA). As restituições somam o excedente, não o devolvido.
 *
 * <p><b>Reenvio:</b> a {@code chaveOperacao} é gerada pelo cliente uma vez por operação. Repetir a mesma chave com o
 * mesmo conteúdo devolve o evento original sem repetir estoque, caixa ou restituição; com outro conteúdo, é recusado.
 * Estornos de cartão ou Pix informam a referência da transação já confirmada, única por loja e meio.
 */
@Service
public class DevolucaoService {

    public enum Tipo { CANCELAMENTO, DEVOLUCAO }

    public enum Destino { REVENDA, DESCARTE }

    public record ItemDevolucao(UUID vendaItemId, BigDecimal quantidade, Destino destino) {
    }

    public record Restituicao(Meio meio, BigDecimal valor, String referenciaExterna) {
    }

    /**
     * valor é o devolvido, proporcional ao total já com desconto da linha original. precoUnitario, descontoPromocional
     * e promocoes são os da venda: a devolução mantém o preço aplicado e sua origem.
     */
    public record ItemDevolvido(UUID id, UUID vendaItemId, UUID produtoId, String sku, String descricao,
                                BigDecimal quantidade, BigDecimal valor, Destino destino, BigDecimal precoUnitario,
                                BigDecimal descontoPromocional, List<AplicacaoRegistrada> promocoes) {
    }

    private record ItemDevolvidoLinha(UUID id, UUID vendaItemId, UUID produtoId, String sku, String descricao,
                                      BigDecimal quantidade, BigDecimal valor, Destino destino, BigDecimal precoUnitario,
                                      BigDecimal descontoPromocional) {
    }

    public record RestituicaoRegistrada(UUID id, Meio meio, BigDecimal valor, String referenciaExterna) {
    }

    /** Parte do saldo de fiado abatida nesta devolução, por parcela do título. */
    public record AbatimentoRegistrado(UUID contaId, UUID parcelaId, BigDecimal valor) {
    }

    /**
     * valorTotal é o devolvido; valorAbatido é a parte que baixou o saldo de fiado; o restante (valorTotal -
     * valorAbatido) é o excedente, restituído ao cliente nas restituições.
     */
    public record Devolucao(UUID id, UUID vendaId, int numero, Tipo tipo, UUID turnoId, UUID operadorId, String motivo,
                            BigDecimal valorTotal, BigDecimal valorAbatido, OffsetDateTime criadoEm,
                            List<ItemDevolvido> itens, List<RestituicaoRegistrada> restituicoes,
                            List<AbatimentoRegistrado> abatimentos) {
    }

    /** `repetido` é verdadeiro quando a chave já tinha um evento (reenvio): nada novo foi gravado. */
    public record ResultadoDevolucao(Devolucao devolucao, boolean repetido) {
    }

    public record ElegibilidadeItem(UUID vendaItemId, UUID produtoId, String sku, String descricao, Unidade unidade,
                                    BigDecimal quantidade, BigDecimal quantidadeDevolvida,
                                    BigDecimal quantidadeElegivel, BigDecimal total, BigDecimal valorDevolvido,
                                    BigDecimal valorElegivel, BigDecimal precoUnitario, BigDecimal descontoPromocional,
                                    List<AplicacaoRegistrada> promocoes) {
    }

    public record ElegibilidadeMeio(Meio meio, BigDecimal pago, BigDecimal restituido, BigDecimal elegivel) {
    }

    /**
     * Situação derivada: CONCLUIDA (nada devolvido), DEVOLVIDA_PARCIAL, DEVOLVIDA ou CANCELADA. Em venda com fiado,
     * saldoFiadoEmAberto é o que uma devolução ainda abate antes de haver excedente (nulo sem fiado) e
     * politicaExcedenteFiado é a política aprovada pela loja para o excedente (nula = ainda não aprovada).
     */
    public record Elegibilidade(UUID vendaId, long numero, String situacao, List<ElegibilidadeItem> itens,
                                List<ElegibilidadeMeio> meios, BigDecimal saldoFiadoEmAberto,
                                String politicaExcedenteFiado) {
    }

    private record VendaTrava(UUID id, long numero, BigDecimal total, BigDecimal troco) {
    }

    private record ItemOriginal(UUID id, UUID produtoId, String sku, String descricao, Unidade unidade,
                                BigDecimal quantidade, BigDecimal total, BigDecimal devolvida, BigDecimal valorDevolvido,
                                BigDecimal precoUnitario, BigDecimal descontoPromocional) {
    }

    private record ExistenteLinha(UUID id, String impressao) {
    }

    private record DevolucaoLinha(UUID id, UUID vendaId, int numero, String tipo, UUID turnoId, UUID operadorId,
                                  String motivo, BigDecimal valorTotal, OffsetDateTime criadoEm) {
    }

    private record Linha(UUID vendaItemId, BigDecimal quantidade, BigDecimal valor, Destino destino, UUID id) {
    }

    private static final BigDecimal MAX_QUANTIDADE = new BigDecimal("99999999999.999");
    private static final BigDecimal MAX_VALOR = new BigDecimal("9999999999.99");
    private static final int MAX_ITENS = VendaService.MAX_ITENS;
    private static final int MAX_RESTITUICOES = 10;

    private static final String SELECT_ITENS_ORIGINAIS = """
            select i.id, i.produto_id, i.sku, i.descricao, i.unidade, i.quantidade, i.total, i.preco_unitario,
                   i.desconto_promocional,
                   coalesce((select sum(d.quantidade) from venda_devolucao_item d where d.venda_item_id = i.id), 0) as devolvida,
                   coalesce((select sum(d.valor) from venda_devolucao_item d where d.venda_item_id = i.id), 0) as valor_devolvido
            from venda_item i where i.venda_id = :v and i.loja_id = :l order by i.sku, i.id
            """;

    private final JdbcClient jdbc;
    private final AuditoriaService auditoria;
    private final CaixaService caixa;
    private final ConfiguracaoService configuracao;
    private final LoteService lotes;
    private final PromocaoService promocoes;
    private final ContaReceberService contas;

    public DevolucaoService(JdbcClient jdbc, AuditoriaService auditoria, CaixaService caixa,
                            ConfiguracaoService configuracao, LoteService lotes, PromocaoService promocoes,
                            ContaReceberService contas) {
        this.contas = contas;
        this.promocoes = promocoes;
        this.configuracao = configuracao;
        this.lotes = lotes;
        this.jdbc = jdbc;
        this.auditoria = auditoria;
        this.caixa = caixa;
    }

    // ---------- registro ----------

    /** Devolução parcial ou total por item. */
    @Transactional
    public ResultadoDevolucao devolver(SessaoUsuario ator, UUID vendaId, String chave, UUID turnoId, String motivo,
                                       List<ItemDevolucao> pedidos, List<Restituicao> restituicoes) {
        if (pedidos == null || pedidos.isEmpty() || pedidos.size() > MAX_ITENS) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS", "Informe de 1 a " + MAX_ITENS + " itens.");
        }
        List<ItemDevolucao> itens = pedidos.stream().map(DevolucaoService::normalizar).toList();
        if (new HashSet<>(itens.stream().map(ItemDevolucao::vendaItemId).toList()).size() != itens.size()) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS", "Cada item da venda aparece uma vez só.");
        }
        return registrar(ator, vendaId, Tipo.DEVOLUCAO, chave, turnoId, motivo, itens, restituicoes);
    }

    /** Cancelamento: devolve tudo o que resta da venda; só vale para venda sem devolução anterior. */
    @Transactional
    public ResultadoDevolucao cancelar(SessaoUsuario ator, UUID vendaId, String chave, UUID turnoId, String motivo,
                                       Destino destino, List<Restituicao> restituicoes) {
        return registrar(ator, vendaId, Tipo.CANCELAMENTO, chave, turnoId, motivo,
                List.of(new ItemDevolucao(null, null, destino == null ? Destino.REVENDA : destino)), restituicoes);
    }

    private ResultadoDevolucao registrar(SessaoUsuario ator, UUID vendaId, Tipo tipo, String chave, UUID turnoId,
                                         String motivo, List<ItemDevolucao> itens, List<Restituicao> restituicoesPedidas) {
        UUID lojaId = ator.lojaId();
        String chaveNorm = chave == null ? "" : chave.trim();
        if (chaveNorm.isEmpty() || chaveNorm.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "CHAVE_OPERACAO_INVALIDA",
                    "Informe a chave da operação (até 80 caracteres), gerada uma vez por operação.");
        }
        if (turnoId == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "TURNO_INVALIDO",
                    "Informe o turno de caixa em que a restituição é paga.");
        }
        String motivoNorm = motivo == null ? "" : motivo.trim();
        if (motivoNorm.length() < 3 || motivoNorm.length() > 200) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "MOTIVO_INVALIDO", "Informe o motivo (de 3 a 200 caracteres).");
        }
        List<Restituicao> restituicoes = (restituicoesPedidas == null ? List.<Restituicao>of() : restituicoesPedidas)
                .stream().map(DevolucaoService::normalizarRestituicao).toList();
        if (restituicoes.size() > MAX_RESTITUICOES) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "RESTITUICOES_INVALIDAS",
                    "Informe até " + MAX_RESTITUICOES + " restituições.");
        }
        String impressao = impressao(vendaId, tipo, turnoId, motivoNorm, itens, restituicoes);

        // Reenvio comum (inclusive com o turno já fechado): devolve o evento original sem tocar em mais nada.
        ExistenteLinha existente = porChave(lojaId, chaveNorm);
        if (existente != null) {
            return reenvio(lojaId, existente, impressao);
        }

        // Ordem fixa de travas: cliente e título de fiado (se houver), turno, venda. Recebimentos e estornos do mesmo
        // título travam o título antes do turno; usar a mesma ordem evita impasse entre eles e a devolução.
        TituloFiado fiado = contas.travarFiadoDaVenda(lojaId, vendaId);
        caixa.travarTurnoParaVenda(ator, turnoId);
        VendaTrava venda = jdbc.sql("select id, numero, total, troco from venda where id = :id and loja_id = :l for update")
                .param("id", vendaId).param("l", lojaId).query(VendaTrava.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "VENDA_NAO_ENCONTRADA", "Venda não encontrada."));
        existente = porChave(lojaId, chaveNorm); // outra requisição com a mesma chave pode ter concluído enquanto esperávamos
        if (existente != null) {
            return reenvio(lojaId, existente, impressao);
        }
        Map<UUID, ItemOriginal> originais = new LinkedHashMap<>();
        jdbc.sql(SELECT_ITENS_ORIGINAIS).param("v", vendaId).param("l", lojaId).query(ItemOriginal.class).list()
                .forEach(i -> originais.put(i.id(), i));

        List<Linha> linhas = new ArrayList<>();
        if (tipo == Tipo.CANCELAMENTO) {
            if (originais.values().stream().anyMatch(i -> i.devolvida().signum() > 0)) {
                throw new NegocioException(HttpStatus.CONFLICT, "VENDA_JA_TEM_DEVOLUCAO",
                        "A venda já tem devolução: cancelamento só vale para venda sem devolução. Devolva os itens restantes.");
            }
            Destino destino = itens.get(0).destino();
            originais.values().forEach(i -> linhas.add(linha(i, i.quantidade(), destino)));
        } else {
            for (ItemDevolucao it : itens) {
                ItemOriginal o = originais.get(it.vendaItemId());
                if (o == null) {
                    throw new NegocioException(HttpStatus.NOT_FOUND, "ITEM_NAO_ENCONTRADO",
                            "O item " + it.vendaItemId() + " não pertence a esta venda.");
                }
                if (o.unidade().inteira() && it.quantidade().stripTrailingZeros().scale() > 0) {
                    throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                            "Produtos em " + o.unidade() + " aceitam apenas quantidade inteira.");
                }
                BigDecimal elegivel = o.quantidade().subtract(o.devolvida());
                if (it.quantidade().compareTo(elegivel) > 0) {
                    throw new NegocioException(HttpStatus.CONFLICT, "DEVOLUCAO_ACIMA_DO_ELEGIVEL", "Devolução de "
                            + it.quantidade().stripTrailingZeros().toPlainString() + " de " + o.sku() + " acima do elegível ("
                            + elegivel.stripTrailingZeros().toPlainString() + " de "
                            + o.quantidade().stripTrailingZeros().toPlainString() + " vendidos).");
                }
                linhas.add(linha(o, it.quantidade(), it.destino()));
            }
        }
        BigDecimal valorTotal = linhas.stream().map(Linha::valor).reduce(BigDecimal.ZERO, BigDecimal::add);
        // Alçada da loja: estorno acima do limite só é aprovado por quem tem ALCADA_SUPERIOR.
        BigDecimal alcadaEstorno = configuracao.politica(lojaId).estornoLimite();
        if (alcadaEstorno != null && valorTotal.compareTo(alcadaEstorno) > 0
                && !ator.permissoes().contains(Permissao.ALCADA_SUPERIOR)) {
            throw new NegocioException(HttpStatus.FORBIDDEN, "ALCADA_SUPERIOR_NECESSARIA", "O estorno de "
                    + valorTotal.toPlainString() + " passa da alçada da loja (" + alcadaEstorno.toPlainString()
                    + "). Peça a aprovação de quem tem alçada superior.");
        }

        // Venda com fiado: o devolvido abate primeiro o saldo em aberto do título; o que passar dele é o excedente.
        BigDecimal abatimento = BigDecimal.ZERO.setScale(2);
        BigDecimal aRestituir = valorTotal;
        if (fiado != null) {
            BigDecimal saldoFiado = contas.saldoEmAberto(lojaId, fiado.contaId());
            abatimento = valorTotal.min(saldoFiado).setScale(2);
            aRestituir = valorTotal.subtract(abatimento);
            if (aRestituir.signum() > 0 && configuracao.excedenteDevolucaoFiado(lojaId) == null) {
                throw new NegocioException(HttpStatus.CONFLICT, "DEVOLUCAO_FIADO_EXCEDENTE_SEM_POLITICA", "A devolução de "
                        + valorTotal.toPlainString() + " abate " + abatimento.toPlainString() + " do saldo de fiado e deixa "
                        + aRestituir.toPlainString() + " de excedente, e a loja ainda não aprovou a política para o excedente. "
                        + "Nada foi registrado: defina a política em configuração ou devolva até o saldo em aberto ("
                        + saldoFiado.toPlainString() + ").");
            }
        }

        // Restituição: soma exatamente o excedente (o devolvido, sem fiado) e, por meio, nunca passa do que foi pago
        // e ainda não restituído.
        BigDecimal somaRestituicoes = restituicoes.stream().map(Restituicao::valor).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (somaRestituicoes.compareTo(aRestituir) != 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "RESTITUICAO_DIVERGENTE", "As restituições somam "
                    + somaRestituicoes.toPlainString() + " e o valor a restituir é " + aRestituir.toPlainString()
                    + (abatimento.signum() > 0 ? " (" + valorTotal.toPlainString() + " devolvidos, " + abatimento.toPlainString()
                    + " abatidos do saldo de fiado)" : "") + ".");
        }
        conferirReferencias(lojaId, restituicoes);
        Map<Meio, BigDecimal> disponivel = elegivelPorMeio(lojaId, venda, fiado);
        Map<Meio, BigDecimal> pedido = new EnumMap<>(Meio.class);
        restituicoes.forEach(r -> pedido.merge(r.meio(), r.valor(), BigDecimal::add));
        pedido.forEach((meio, valor) -> {
            if (valor.compareTo(disponivel.getOrDefault(meio, BigDecimal.ZERO)) > 0) {
                throw new NegocioException(HttpStatus.CONFLICT, "RESTITUICAO_ACIMA_DO_PAGO", "A restituição em " + meio
                        + " (" + valor.toPlainString() + ") passa do que foi pago nesse meio e ainda não foi restituído ("
                        + disponivel.getOrDefault(meio, BigDecimal.ZERO).toPlainString() + ").");
            }
        });

        UUID id = UUID.randomUUID();
        BigDecimal dinheiro = pedido.getOrDefault(Meio.DINHEIRO, BigDecimal.ZERO);
        UUID movimentoId = dinheiro.signum() > 0 ? UUID.randomUUID() : null;
        int numero = jdbc.sql("select coalesce(max(numero), 0) + 1 from venda_devolucao where venda_id = :v")
                .param("v", vendaId).query(Integer.class).single();
        int criado = jdbc.sql("""
                insert into venda_devolucao (id, loja_id, venda_id, numero, tipo, chave_operacao, impressao, turno_id,
                                             operador_id, motivo, valor_total, caixa_movimento_id)
                values (:id, :l, :v, :n, :tipo, :chave, :imp, :t, :op, :m, :tot, :mov)
                on conflict (loja_id, chave_operacao) do nothing
                """)
                .param("id", id).param("l", lojaId).param("v", vendaId).param("n", numero).param("tipo", tipo.name())
                .param("chave", chaveNorm).param("imp", impressao).param("t", turnoId).param("op", ator.usuarioId())
                .param("m", motivoNorm).param("tot", valorTotal).param("mov", movimentoId).update();
        if (criado == 0) {
            return reenvio(lojaId, porChave(lojaId, chaveNorm), impressao);
        }

        for (Linha l : linhas) {
            ItemOriginal o = originais.get(l.vendaItemId());
            jdbc.sql("""
                    insert into venda_devolucao_item (id, loja_id, devolucao_id, venda_item_id, produto_id, quantidade, valor, destino)
                    values (:id, :l, :d, :vi, :p, :q, :v, :dest)
                    """)
                    .param("id", l.id()).param("l", lojaId).param("d", id).param("vi", l.vendaItemId())
                    .param("p", o.produtoId()).param("q", l.quantidade()).param("v", l.valor()).param("dest", l.destino().name())
                    .update();
        }
        devolverAoEstoque(ator, lojaId, linhas, originais);
        if (abatimento.signum() > 0) {
            contas.abaterSaldoFiado(ator, id, fiado.contaId(), abatimento);
        }
        if (movimentoId != null) {
            caixa.lancarDevolucao(lojaId, ator.usuarioId(), turnoId, movimentoId, id, venda.numero(), dinheiro);
        }
        for (Restituicao r : restituicoes) {
            try {
                jdbc.sql("""
                        insert into venda_devolucao_restituicao (id, loja_id, devolucao_id, meio, valor, referencia_externa)
                        values (:id, :l, :d, :meio, :valor, :ref)
                        """)
                        .param("id", UUID.randomUUID()).param("l", lojaId).param("d", id).param("meio", r.meio().name())
                        .param("valor", r.valor()).param("ref", r.referenciaExterna()).update();
            } catch (DuplicateKeyException e) {
                throw new NegocioException(HttpStatus.CONFLICT, "REFERENCIA_RESTITUICAO_JA_REGISTRADA",
                        "Este estorno já está registrado em uma devolução desta loja.");
            }
        }
        auditoria.registrar(lojaId, ator.usuarioId(), tipo == Tipo.CANCELAMENTO ? "VENDA_CANCELADA" : "VENDA_DEVOLVIDA",
                "VENDA", vendaId.toString(), "numero=" + venda.numero() + " devolucao=" + id + " seq=" + numero
                        + " turno=" + turnoId + " itens=" + linhas.size() + " valor=" + valorTotal.toPlainString()
                        + " abatido=" + abatimento.toPlainString() + " dinheiro=" + dinheiro.toPlainString() + " motivo=" + motivoNorm);
        return new ResultadoDevolucao(obter(lojaId, id), false);
    }

    /** Valor e quantidade do item neste evento; a última unidade leva o resto do arredondamento. */
    private static Linha linha(ItemOriginal o, BigDecimal quantidade, Destino destino) {
        BigDecimal acumulada = o.devolvida().add(quantidade);
        BigDecimal valorAcumulado = acumulada.compareTo(o.quantidade()) == 0 ? o.total()
                : o.total().multiply(acumulada).divide(o.quantidade(), 2, RoundingMode.HALF_UP);
        return new Linha(o.id(), quantidade, valorAcumulado.subtract(o.valorDevolvido()), destino, UUID.randomUUID());
    }

    /**
     * Devolve ao saldo só o que volta para revenda. Em ordem fixa de produto (evita impasse entre eventos); o
     * movimento DEVOLUCAO_CLIENTE é único por item devolvido.
     */
    private void devolverAoEstoque(SessaoUsuario ator, UUID lojaId, List<Linha> linhas, Map<UUID, ItemOriginal> originais) {
        Map<UUID, BigDecimal> totais = new TreeMap<>();
        linhas.stream().filter(l -> l.destino() == Destino.REVENDA)
                .forEach(l -> totais.merge(originais.get(l.vendaItemId()).produtoId(), l.quantidade(), BigDecimal::add));
        totais.forEach((produtoId, qtd) -> jdbc.sql("""
                insert into estoque_saldo (produto_id, loja_id, quantidade) values (:p, :l, :q)
                on conflict (produto_id) do update
                    set quantidade = estoque_saldo.quantidade + :q, atualizado_em = now()
                """).param("p", produtoId).param("l", lojaId).param("q", qtd).update());
        for (Linha l : linhas) {
            if (l.destino() != Destino.REVENDA) {
                continue;
            }
            UUID movimentoId = UUID.randomUUID();
            jdbc.sql("""
                    insert into estoque_movimento (id, loja_id, produto_id, tipo, quantidade, origem_tipo, origem_id, operador_id)
                    values (:id, :l, :p, 'DEVOLUCAO_CLIENTE', :q, 'DEVOLUCAO_ITEM', :o, :op)
                    """)
                    .param("id", movimentoId).param("l", lojaId).param("p", originais.get(l.vendaItemId()).produtoId())
                    .param("q", l.quantidade()).param("o", l.id()).param("op", ator.usuarioId()).update();
            // O item volta ao(s) lote(s) de onde a venda o tirou; a linha do saldo já está travada acima.
            lotes.gravarRazao(lojaId, movimentoId, lotes.devolver(lojaId, l.vendaItemId(), l.quantidade()), 1);
        }
    }

    /**
     * Quanto ainda pode ser restituído por meio: o que foi pago em cartão ou Pix, e o dinheiro líquido
     * (total menos o que foi pago nos demais meios; o troco não volta), menos o já restituído.
     */
    private Map<Meio, BigDecimal> elegivelPorMeio(UUID lojaId, VendaTrava venda, TituloFiado fiado) {
        Map<Meio, BigDecimal> pago = new EnumMap<>(Meio.class);
        jdbc.sql("select meio, sum(valor) as valor from venda_pagamento where venda_id = :v and loja_id = :l group by meio")
                .param("v", venda.id()).param("l", lojaId)
                .query((rs, n) -> Map.entry(Meio.valueOf(rs.getString("meio")), rs.getBigDecimal("valor"))).list()
                .forEach(e -> pago.put(e.getKey(), e.getValue()));
        BigDecimal naoDinheiro = pago.entrySet().stream().filter(e -> e.getKey() != Meio.DINHEIRO)
                .map(Map.Entry::getValue).reduce(BigDecimal.ZERO, BigDecimal::add);
        // A parte a prazo não foi paga na venda: sai do dinheiro líquido e só volta ao que é restituível pelo que o
        // cliente pagou depois, por meio, nos recebimentos do título.
        BigDecimal aPrazo = fiado == null ? BigDecimal.ZERO : fiado.valorBruto();
        pago.put(Meio.DINHEIRO, venda.total().subtract(aPrazo).subtract(naoDinheiro));
        if (fiado != null) {
            contas.recebidoPorMeio(lojaId, fiado.contaId())
                    .forEach((meio, valor) -> pago.merge(Meio.valueOf(meio), valor, BigDecimal::add));
        }
        pago.values().removeIf(v -> v.signum() == 0);
        Map<Meio, BigDecimal> elegivel = new EnumMap<>(Meio.class);
        pago.forEach((meio, valor) -> elegivel.put(meio, valor.subtract(restituido(lojaId, venda.id(), meio))));
        return elegivel;
    }

    private BigDecimal restituido(UUID lojaId, UUID vendaId, Meio meio) {
        return jdbc.sql("""
                select coalesce(sum(r.valor), 0) from venda_devolucao_restituicao r
                join venda_devolucao d on d.id = r.devolucao_id
                where d.venda_id = :v and d.loja_id = :l and r.meio = :m
                """).param("v", vendaId).param("l", lojaId).param("m", meio.name()).query(BigDecimal.class).single();
    }

    /** Estorno de cartão ou Pix já registrado em outra devolução: informa qual, sem restituir de novo. */
    private void conferirReferencias(UUID lojaId, List<Restituicao> restituicoes) {
        for (Restituicao r : restituicoes) {
            if (r.referenciaExterna() == null) {
                continue;
            }
            UUID outra = jdbc.sql("""
                    select d.id from venda_devolucao_restituicao r join venda_devolucao d on d.id = r.devolucao_id
                    where r.loja_id = :l and r.meio = :m and lower(r.referencia_externa) = lower(:r)
                    """).param("l", lojaId).param("m", r.meio().name()).param("r", r.referenciaExterna())
                    .query(UUID.class).optional().orElse(null);
            if (outra != null) {
                throw new NegocioException(HttpStatus.CONFLICT, "REFERENCIA_RESTITUICAO_JA_REGISTRADA", "O estorno "
                        + r.referenciaExterna() + " já pertence à devolução " + outra + ". Consulte a devolução em vez de registrar de novo.");
            }
        }
    }

    private ResultadoDevolucao reenvio(UUID lojaId, ExistenteLinha existente, String impressao) {
        if (!existente.impressao().equals(impressao)) {
            throw new NegocioException(HttpStatus.CONFLICT, "CHAVE_OPERACAO_REUTILIZADA",
                    "Esta chave de operação já foi usada com outro conteúdo.");
        }
        return new ResultadoDevolucao(obter(lojaId, existente.id()), true);
    }

    private ExistenteLinha porChave(UUID lojaId, String chave) {
        return jdbc.sql("select id, impressao from venda_devolucao where loja_id = :l and chave_operacao = :c")
                .param("l", lojaId).param("c", chave).query(ExistenteLinha.class).optional().orElse(null);
    }

    // ---------- consulta ----------

    @Transactional(readOnly = true)
    public Devolucao obter(UUID lojaId, UUID id) {
        DevolucaoLinha l = jdbc.sql("""
                select id, venda_id, numero, tipo, turno_id, operador_id, motivo, valor_total, criado_em
                from venda_devolucao where id = :id and loja_id = :l
                """).param("id", id).param("l", lojaId).query(DevolucaoLinha.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "DEVOLUCAO_NAO_ENCONTRADA", "Devolução não encontrada."));
        return montar(lojaId, l);
    }

    @Transactional(readOnly = true)
    public List<Devolucao> listar(UUID lojaId, UUID vendaId) {
        conferirVenda(lojaId, vendaId);
        return jdbc.sql("""
                select id, venda_id, numero, tipo, turno_id, operador_id, motivo, valor_total, criado_em
                from venda_devolucao where venda_id = :v and loja_id = :l order by numero
                """).param("v", vendaId).param("l", lojaId).query(DevolucaoLinha.class).list().stream()
                .map(l -> montar(lojaId, l)).toList();
    }

    /** O que ainda pode ser devolvido (por item e por meio) e a situação derivada da venda. */
    @Transactional(readOnly = true)
    public Elegibilidade elegibilidade(UUID lojaId, UUID vendaId) {
        VendaTrava venda = conferirVenda(lojaId, vendaId);
        List<ItemOriginal> originais = jdbc.sql(SELECT_ITENS_ORIGINAIS).param("v", vendaId).param("l", lojaId)
                .query(ItemOriginal.class).list();
        Map<UUID, List<AplicacaoRegistrada>> aplicacoes = promocoes.aplicacoesDosItens(lojaId,
                originais.stream().map(ItemOriginal::id).toList());
        List<ElegibilidadeItem> itens = originais.stream().map(o -> new ElegibilidadeItem(o.id(), o.produtoId(), o.sku(),
                o.descricao(), o.unidade(), o.quantidade(), o.devolvida(), o.quantidade().subtract(o.devolvida()),
                o.total(), o.valorDevolvido(), o.total().subtract(o.valorDevolvido()), o.precoUnitario(),
                o.descontoPromocional(), aplicacoes.getOrDefault(o.id(), List.of()))).toList();
        TituloFiado fiado = contas.tituloFiadoDaVenda(lojaId, vendaId);
        Map<Meio, BigDecimal> elegivel = elegivelPorMeio(lojaId, venda, fiado);
        List<ElegibilidadeMeio> meios = new ArrayList<>();
        elegivel.forEach((meio, valor) -> {
            BigDecimal restituido = restituido(lojaId, vendaId, meio);
            meios.add(new ElegibilidadeMeio(meio, valor.add(restituido), restituido, valor));
        });
        boolean algumaDevolucao = originais.stream().anyMatch(o -> o.devolvida().signum() > 0);
        boolean tudo = originais.stream().allMatch(o -> o.devolvida().compareTo(o.quantidade()) == 0);
        boolean cancelada = jdbc.sql("select exists (select 1 from venda_devolucao where venda_id = :v and tipo = 'CANCELAMENTO')")
                .param("v", vendaId).query(Boolean.class).single();
        String situacao = cancelada ? "CANCELADA" : tudo ? "DEVOLVIDA" : algumaDevolucao ? "DEVOLVIDA_PARCIAL" : "CONCLUIDA";
        return new Elegibilidade(vendaId, venda.numero(), situacao, itens, meios,
                fiado == null ? null : contas.saldoEmAberto(lojaId, fiado.contaId()),
                fiado == null ? null : configuracao.excedenteDevolucaoFiado(lojaId));
    }

    private VendaTrava conferirVenda(UUID lojaId, UUID vendaId) {
        return jdbc.sql("select id, numero, total, troco from venda where id = :id and loja_id = :l")
                .param("id", vendaId).param("l", lojaId).query(VendaTrava.class).optional()
                .orElseThrow(() -> new NegocioException(HttpStatus.NOT_FOUND, "VENDA_NAO_ENCONTRADA", "Venda não encontrada."));
    }

    private Devolucao montar(UUID lojaId, DevolucaoLinha l) {
        List<ItemDevolvidoLinha> linhas = jdbc.sql("""
                select d.id, d.venda_item_id, d.produto_id, i.sku, i.descricao, d.quantidade, d.valor, d.destino,
                       i.preco_unitario, i.desconto_promocional
                from venda_devolucao_item d join venda_item i on i.id = d.venda_item_id
                where d.devolucao_id = :d and d.loja_id = :l order by i.sku, d.id
                """).param("d", l.id()).param("l", lojaId).query(ItemDevolvidoLinha.class).list();
        Map<UUID, List<AplicacaoRegistrada>> aplicacoes = promocoes.aplicacoesDosItens(lojaId,
                linhas.stream().map(ItemDevolvidoLinha::vendaItemId).toList());
        List<ItemDevolvido> itens = linhas.stream().map(i -> new ItemDevolvido(i.id(), i.vendaItemId(), i.produtoId(),
                i.sku(), i.descricao(), i.quantidade(), i.valor(), i.destino(), i.precoUnitario(), i.descontoPromocional(),
                aplicacoes.getOrDefault(i.vendaItemId(), List.of()))).toList();
        List<RestituicaoRegistrada> restituicoes = jdbc.sql("""
                select id, meio, valor, referencia_externa from venda_devolucao_restituicao
                where devolucao_id = :d and loja_id = :l order by meio, id
                """).param("d", l.id()).param("l", lojaId).query(RestituicaoRegistrada.class).list();
        List<AbatimentoRegistrado> abatimentos = jdbc.sql("""
                select conta_id, parcela_id, valor from venda_devolucao_abatimento
                where devolucao_id = :d and loja_id = :l order by criado_em, id
                """).param("d", l.id()).param("l", lojaId).query(AbatimentoRegistrado.class).list();
        BigDecimal abatido = abatimentos.stream().map(AbatimentoRegistrado::valor).reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
        return new Devolucao(l.id(), l.vendaId(), l.numero(), Tipo.valueOf(l.tipo()), l.turnoId(), l.operadorId(),
                l.motivo(), l.valorTotal(), abatido, l.criadoEm(), itens, restituicoes, abatimentos);
    }

    // ---------- apoio ----------

    private static ItemDevolucao normalizar(ItemDevolucao i) {
        if (i == null || i.vendaItemId() == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "ITENS_INVALIDOS", "Cada item precisa do item da venda original.");
        }
        BigDecimal q = i.quantidade();
        if (q == null || q.signum() <= 0 || q.stripTrailingZeros().scale() > 3 || q.compareTo(MAX_QUANTIDADE) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "QUANTIDADE_INVALIDA",
                    "A quantidade deve ser maior que zero, com no máximo 3 casas decimais.");
        }
        if (i.destino() == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "DESTINO_INVALIDO",
                    "Informe o destino físico do item: REVENDA ou DESCARTE.");
        }
        return new ItemDevolucao(i.vendaItemId(), q.setScale(3), i.destino());
    }

    private static Restituicao normalizarRestituicao(Restituicao r) {
        if (r == null || r.meio() == null) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "RESTITUICOES_INVALIDAS", "Cada restituição precisa de um meio.");
        }
        BigDecimal v = r.valor();
        if (v == null || v.signum() <= 0 || v.stripTrailingZeros().scale() > 2 || v.compareTo(MAX_VALOR) > 0) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VALOR_INVALIDO",
                    "O valor da restituição deve ser maior que zero, com até 2 casas decimais.");
        }
        String ref = r.referenciaExterna() == null ? "" : r.referenciaExterna().trim();
        if (r.meio() == Meio.DINHEIRO) {
            if (!ref.isEmpty()) {
                throw new NegocioException(HttpStatus.BAD_REQUEST, "REFERENCIA_INVALIDA", "Restituição em dinheiro não tem referência externa.");
            }
            return new Restituicao(r.meio(), v.setScale(2), null);
        }
        if (ref.isEmpty() || ref.length() > 80) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "REFERENCIA_INVALIDA",
                    "Estorno de cartão ou Pix exige a referência da transação confirmada (até 80 caracteres).");
        }
        return new Restituicao(r.meio(), v.setScale(2), ref);
    }

    /** Resumo estável do conteúdo; a ordem dos itens e das restituições não altera o resultado. */
    private static String impressao(UUID vendaId, Tipo tipo, UUID turnoId, String motivo, List<ItemDevolucao> itens,
                                    List<Restituicao> restituicoes) {
        List<String> linhas = new ArrayList<>();
        for (ItemDevolucao i : itens) {
            linhas.add("I|" + i.vendaItemId() + "|" + (i.quantidade() == null ? "" : i.quantidade().toPlainString()) + "|" + i.destino());
        }
        for (Restituicao r : restituicoes) {
            linhas.add("R|" + r.meio() + "|" + r.valor().toPlainString() + "|"
                    + (r.referenciaExterna() == null ? "" : r.referenciaExterna().toLowerCase()));
        }
        linhas.sort(Comparator.naturalOrder());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((vendaId + "\n" + tipo + "\n" + turnoId + "\n" + motivo + "\n" + String.join("\n", linhas))
                            .getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
