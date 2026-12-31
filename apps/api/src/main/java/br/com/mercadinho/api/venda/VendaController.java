package br.com.mercadinho.api.venda;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.venda.VendaService.ItemVenda;
import br.com.mercadinho.api.venda.VendaService.Meio;
import br.com.mercadinho.api.venda.VendaService.PagamentoVenda;
import br.com.mercadinho.api.venda.VendaService.Venda;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Vendas do PDV. Finalizar exige PDV_OPERAR (e ser o operador do turno); consultar aceita também relatórios. */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/vendas")
@Tag(name = "Vendas")
public class VendaController {

    public record ItemRequisicao(
            @NotNull UUID produtoId,
            @NotNull BigDecimal quantidade,
            BigDecimal desconto,
            BigDecimal precoEsperado,
            BigDecimal descontoPromocionalEsperado) {
    }

    public record PagamentoRequisicao(
            @NotNull Meio meio,
            @NotNull BigDecimal valor,
            @Size(max = 80) String referenciaExterna) {
    }

    public record VendaRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotNull UUID turnoId,
            @NotEmpty @Size(max = VendaService.MAX_ITENS) List<@Valid @NotNull ItemRequisicao> itens,
            @Size(max = VendaService.MAX_PAGAMENTOS) List<@Valid @NotNull PagamentoRequisicao> pagamentos,
            @Valid AprovacaoRequisicao aprovacaoDesconto,
            @Valid ContingenciaRequisicao contingencia,
            UUID clienteId,
            @Valid FiadoRequisicao fiado) {
    }

    /** Parte do total a prazo: valor e prazo (15 ou 30 dias; omitido usa o padrão da loja). Exige `clienteId`. */
    public record FiadoRequisicao(@NotNull BigDecimal valor, Integer prazoDias) {
    }

    /** Venda concluída sem rede (PDV-04): `realizadaEm` é o horário do terminal, só informativo. */
    public record ContingenciaRequisicao(@NotNull java.time.OffsetDateTime realizadaEm) {
    }

    /** Gerente ou supervisor presente: informa as próprias credenciais para aprovar o desconto deste operador. */
    public record AprovacaoRequisicao(@NotBlank @Size(max = 160) String email, @NotBlank @Size(max = 200) String senha) {
        @Override
        public String toString() {
            return "AprovacaoRequisicao[***]";
        }
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.PDV_OPERAR, Permissao.RELATORIO_CONSULTAR);

    private final Acesso acesso;
    private final VendaService vendas;

    public VendaController(Acesso acesso, VendaService vendas) {
        this.acesso = acesso;
        this.vendas = vendas;
    }

    @PostMapping
    @Operation(summary = "Finaliza a venda: grava itens (com o preço vigente), desconto, pagamentos e troco, baixa o estoque "
            + "e lança o dinheiro líquido no turno, tudo numa transação. 201 na primeira vez; reenvio com a mesma "
            + "chaveOperacao devolve 200 com a venda original, sem nova cobrança, baixa ou comprovante. "
            + "Cartão e Pix informam a referência da transação já confirmada (única por loja e meio). "
            + "Desconto: o operador com DESCONTO_APROVAR aprova sozinho; os demais enviam aprovacaoDesconto com as credenciais "
            + "do gerente ou supervisor presente (403 DESCONTO_NAO_AUTORIZADO ou APROVACAO_INVALIDA). "
            + "Com `contingencia` (venda concluída sem rede, PDV-04) a API reconfere a política da loja: 409 "
            + "CONTINGENCIA_NAO_PERMITIDA, CONTINGENCIA_TERMINAL_NAO_PERMITIDO, CONTINGENCIA_MEIO_NAO_PERMITIDO ou "
            + "CONTINGENCIA_DESCONTO_NAO_PERMITIDO; a venda guarda origem, horário e versão da política. "
            + "Cliente e fiado (CLI-01): `clienteId` identifica um cliente cadastrado e ativo da loja (409 CLIENTE_INVALIDO ou "
            + "CLIENTE_INATIVO); com ele, qualquer saldo de fiado em aberto bloqueia a venda (409 CLIENTE_BLOQUEADO_FIADO) "
            + "em qualquer meio de pagamento. `fiado` {valor, prazoDias 15|30} deixa essa parte do total a prazo e gera o título "
            + "na mesma transação (exige clienteId: 400 CLIENTE_OBRIGATORIO); cartão, Pix e dinheiro cobrem o restante, e "
            + "pagamentos pode ser vazio quando o fiado cobre tudo. Contingência não aceita cliente nem fiado "
            + "(409 CONTINGENCIA_CLIENTE_NAO_PERMITIDO). "
            + "Promoções (CAT-03): a API aplica as promoções vigentes de cada produto (no instante da venda, ou em "
            + "contingencia.realizadaEm), grava no item o desconto promocional e as regras aplicadas e devolve ambos; "
            + "desconto passa a ser só o desconto manual e exige aprovação como antes. descontoPromocionalEsperado "
            + "é o desconto de promoção que o PDV exibiu: se diferir do calculado, 409 PROMOCAO_ALTERADA. "
            + "409: ESTOQUE_INSUFICIENTE (só com saldo negativo desligado), PRECO_ALTERADO, PROMOCAO_ALTERADA, TURNO_FECHADO, REFERENCIA_PAGAMENTO_JA_REGISTRADA, "
            + "CHAVE_OPERACAO_REUTILIZADA")
    public ResponseEntity<Venda> finalizar(@PathVariable UUID lojaId, @Valid @RequestBody VendaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.PDV_OPERAR);
        var itens = r.itens().stream()
                .map(i -> new ItemVenda(i.produtoId(), i.quantidade(), i.desconto(), i.precoEsperado(),
                        i.descontoPromocionalEsperado())).toList();
        var pagamentos = (r.pagamentos() == null ? List.<PagamentoRequisicao>of() : r.pagamentos()).stream()
                .map(p -> new PagamentoVenda(p.meio(), p.valor(), p.referenciaExterna())).toList();
        var aprovacao = r.aprovacaoDesconto() == null ? null
                : new VendaService.AprovacaoDesconto(r.aprovacaoDesconto().email(), r.aprovacaoDesconto().senha());
        var origem = r.contingencia() == null ? null : new VendaService.Contingencia(r.contingencia().realizadaEm());
        var fiado = r.fiado() == null ? null : new VendaService.Fiado(r.fiado().valor(), r.fiado().prazoDias());
        var res = vendas.finalizar(sessao, r.chaveOperacao(), r.turnoId(), itens, pagamentos, aprovacao, origem,
                r.clienteId(), fiado);
        return ResponseEntity.status(res.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(res.venda());
    }

    @GetMapping
    @Operation(summary = "Lista vendas (filtros: turnoId, referenciaPagamento, numero), da mais recente à mais antiga. Com numero "
            + "localiza a venda da loja pelo número do comprovante, por mais antiga que seja. Com "
            + "referenciaPagamento localiza a venda pela transação de cartão ou Pix após um timeout; lista vazia "
            + "significa que nada foi registrado e o caso segue para a conciliação")
    public List<Venda> listar(@PathVariable UUID lojaId, @RequestParam(required = false) UUID turnoId,
                              @RequestParam(required = false) String referenciaPagamento,
                              @RequestParam(required = false) Long numero,
                              @RequestParam(defaultValue = "50") int limite,
                              @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return vendas.listar(lojaId, turnoId, referenciaPagamento, numero, limite, deslocamento);
    }

    @GetMapping("/{vendaId}")
    @Operation(summary = "Consulta a venda concluída (base da reimpressão do comprovante, que preserva a venda original)")
    public Venda obter(@PathVariable UUID lojaId, @PathVariable UUID vendaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return vendas.obter(lojaId, vendaId);
    }
}
