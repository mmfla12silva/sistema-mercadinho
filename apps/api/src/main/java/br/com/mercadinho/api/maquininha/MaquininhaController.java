package br.com.mercadinho.api.maquininha;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.maquininha.MaquininhaService.ResolucaoManual;
import br.com.mercadinho.api.maquininha.MaquininhaService.ResultadoEstorno;
import br.com.mercadinho.api.maquininha.MaquininhaService.Transacao;
import br.com.mercadinho.api.maquininha.MaquininhaService.TransacaoDetalhada;
import br.com.mercadinho.api.venda.VendaService.Meio;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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

/** Cobrança no terminal de cartão (PDV-05). Cada rota valida a loja da sessão e a permissão da ação. */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/maquininha")
@Tag(name = "Maquininha de cartão")
public class MaquininhaController {

    public record CobrancaRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotNull UUID turnoId,
            @NotNull Meio meio,
            @NotNull BigDecimal valor,
            Integer parcelas) {
    }

    public record MotivoRequisicao(@NotBlank @Size(min = 5, max = 200) String motivo) {
    }

    public record EstornoRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            BigDecimal valor,
            @NotBlank @Size(min = 5, max = 200) String motivo) {
    }

    public record ResolucaoRequisicao(
            @NotNull ResolucaoManual acao,
            @Size(max = 80) String referencia,
            @NotBlank @Size(min = 5, max = 200) String motivo) {
    }

    private static final Set<Permissao> LEITURA =
            Set.of(Permissao.PDV_OPERAR, Permissao.RELATORIO_CONSULTAR, Permissao.CONCILIACAO_GERENCIAR);
    private static final Set<Permissao> CONSULTA_AO_PROVEDOR = Set.of(Permissao.PDV_OPERAR, Permissao.CONCILIACAO_GERENCIAR);

    private final Acesso acesso;
    private final MaquininhaService maquininha;

    public MaquininhaController(Acesso acesso, MaquininhaService maquininha) {
        this.acesso = acesso;
        this.maquininha = maquininha;
    }

    @PostMapping("/transacoes")
    @Operation(summary = "Inicia a cobrança do valor exato no terminal do turno (PDV_OPERAR, operador do turno aberto). "
            + "A tentativa é gravada antes de falar com o terminal. 201 na primeira vez; reenvio com a mesma chaveOperacao "
            + "devolve 200 com a tentativa original (consultando o terminal se ainda estiver em aberto), sem nova cobrança. "
            + "A situação volta como APROVADA, RECUSADA, CANCELADA (desistência) ou PENDENTE (sem retorno: consulte e, se "
            + "preciso, concilie). 409: MAQUININHA_NAO_CONFIGURADA, TRANSACAO_CARTAO_PENDENTE (há tentativa em aberto no "
            + "terminal), CHAVE_OPERACAO_REUTILIZADA, MEIO_PAGAMENTO_INATIVO, TURNO_FECHADO. 400: PARCELAS_INVALIDAS, VALOR_INVALIDO")
    public ResponseEntity<Transacao> iniciar(@PathVariable UUID lojaId, @Valid @RequestBody CobrancaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.PDV_OPERAR);
        var res = maquininha.iniciar(sessao, r.chaveOperacao(), r.turnoId(), r.meio(), r.valor(), r.parcelas());
        return ResponseEntity.status(res.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(res.transacao());
    }

    @GetMapping("/transacoes")
    @Operation(summary = "Lista tentativas (filtros: turnoId, situacao, apenasEmAberto). Com apenasEmAberto=true traz as "
            + "pendências (INICIADA e PENDENTE) que a conciliação precisa tratar")
    public List<Transacao> listar(@PathVariable UUID lojaId, @RequestParam(required = false) UUID turnoId,
                                  @RequestParam(required = false) String situacao,
                                  @RequestParam(defaultValue = "false") boolean apenasEmAberto,
                                  @RequestParam(defaultValue = "50") int limite) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return maquininha.listar(lojaId, turnoId, situacao, apenasEmAberto, limite);
    }

    @GetMapping("/transacoes/{id}")
    @Operation(summary = "Tentativa com a trilha imutável de eventos (início, retorno, consulta, cancelamento, estorno)")
    public TransacaoDetalhada obter(@PathVariable UUID lojaId, @PathVariable UUID id) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return maquininha.detalhar(lojaId, id);
    }

    @PostMapping("/transacoes/{id}/consulta")
    @Operation(summary = "Esclarece uma tentativa em aberto consultando o terminal pela correlação original, sem cobrar. "
            + "Use após timeout, queda ou reinício, antes de qualquer nova cobrança")
    public Transacao consultar(@PathVariable UUID lojaId, @PathVariable UUID id) {
        var sessao = acesso.exigirAlguma(lojaId, CONSULTA_AO_PROVEDOR);
        return maquininha.consultar(sessao, id);
    }

    @PostMapping("/transacoes/{id}/cancelamento")
    @Operation(summary = "Cancela a tentativa em aberto (PDV_OPERAR) ou desfaz aprovação ainda sem venda (exige também "
            + "ESTORNO_APROVAR). Aprovação já ligada a venda só sai pelo estorno. 409: TRANSACAO_JA_APROVADA, "
            + "TRANSACAO_VINCULADA_A_VENDA, CANCELAMENTO_RECUSADO; 503: MAQUININHA_INDISPONIVEL (nada muda)")
    public Transacao cancelar(@PathVariable UUID lojaId, @PathVariable UUID id, @Valid @RequestBody MotivoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.PDV_OPERAR);
        return maquininha.cancelar(sessao, id, r.motivo());
    }

    @PostMapping("/transacoes/{id}/estorno")
    @Operation(summary = "Estorna, total ou parcialmente, uma aprovação já ligada a uma venda (ESTORNO_APROVAR). Fica ligado à "
            + "transação original, ao operador e ao motivo; a chaveOperacao torna o reenvio seguro (200, sem estornar de novo). "
            + "Devolve a referenciaEstorno, que a devolução ou o cancelamento da venda informa na restituição. 409: "
            + "TRANSACAO_NAO_ESTORNAVEL, ESTORNO_MAIOR_QUE_O_COBRADO, ESTORNO_RECUSADO")
    public ResponseEntity<ResultadoEstorno> estornar(@PathVariable UUID lojaId, @PathVariable UUID id,
                                                     @Valid @RequestBody EstornoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.ESTORNO_APROVAR);
        var res = maquininha.estornar(sessao, id, r.chaveOperacao(), r.valor(), r.motivo());
        return ResponseEntity.status(res.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(res);
    }

    @PostMapping("/transacoes/{id}/resolucao-manual")
    @Operation(summary = "Registro manual autorizado (CAIXA_AUTORIZAR) para queda de internet ou falha do terminal (#30): "
            + "encerra uma tentativa em aberto como COBRADA (com a referência do comprovante) ou NAO_COBRADA. Se o terminal "
            + "já souber o desfecho, ele prevalece. Libera o terminal para outra cobrança")
    public Transacao resolver(@PathVariable UUID lojaId, @PathVariable UUID id, @Valid @RequestBody ResolucaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CAIXA_AUTORIZAR);
        return maquininha.resolverManualmente(sessao, id, r.acao(), r.referencia(), r.motivo());
    }
}
