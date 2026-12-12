package br.com.mercadinho.api.caixa;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.caixa.CaixaService.Conciliacao;
import br.com.mercadinho.api.caixa.CaixaService.Fechamento;
import br.com.mercadinho.api.caixa.CaixaService.Movimento;
import br.com.mercadinho.api.caixa.CaixaService.ResultadoMovimento;
import br.com.mercadinho.api.caixa.CaixaService.Turno;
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

/**
 * Turno de caixa e numerário. Abrir e movimentar exigem CAIXA_OPERAR (e ser o operador do turno); autorizar
 * e rejeitar sangrias exigem CAIXA_AUTORIZAR. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/caixa")
@Tag(name = "Caixa")
public class CaixaController {

    public record AberturaRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotBlank @Size(max = 40) String terminal,
            @NotNull BigDecimal fundoInicial) {
    }

    public record MovimentoRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotNull BigDecimal valor,
            @NotBlank @Size(max = 200) String motivo) {
    }

    public record FechamentoRequisicao(
            @NotBlank @Size(max = 80) String chaveOperacao,
            @NotNull BigDecimal valorContado,
            @Size(max = 200) String justificativa) {
    }

    public record RejeicaoRequisicao(@NotBlank @Size(max = 200) String motivo) {
    }

    public record Politica(BigDecimal limiteSangriaSemAutorizacao, BigDecimal toleranciaDiferencaFechamento) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.CAIXA_OPERAR, Permissao.CAIXA_AUTORIZAR,
            Permissao.RELATORIO_CONSULTAR);

    private final Acesso acesso;
    private final CaixaService caixa;

    public CaixaController(Acesso acesso, CaixaService caixa) {
        this.acesso = acesso;
        this.caixa = caixa;
    }

    @GetMapping("/politica")
    @Operation(summary = "Limite de sangria que o operador lança sem autorização (acima dele exige CAIXA_AUTORIZAR)")
    public Politica politica(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return new Politica(caixa.limiteSemAutorizacao(lojaId), caixa.toleranciaFechamento());
    }

    @PostMapping("/turnos")
    @Operation(summary = "Abre o turno do operador da sessão no terminal, com o fundo inicial. Um turno aberto por "
            + "terminal e por operador: 409 TERMINAL_COM_TURNO_ABERTO / OPERADOR_COM_TURNO_ABERTO. 201 na primeira vez; "
            + "reenvio com a mesma chaveOperacao devolve 200 com o turno original")
    public ResponseEntity<Turno> abrir(@PathVariable UUID lojaId, @Valid @RequestBody AberturaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CAIXA_OPERAR);
        var res = caixa.abrir(sessao, r.chaveOperacao(), r.terminal(), r.fundoInicial());
        return ResponseEntity.status(res.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(res.turno());
    }

    @GetMapping("/turnos")
    @Operation(summary = "Lista turnos (filtros: status, terminal, operadorId), do mais recente ao mais antigo, com saldo")
    public List<Turno> listarTurnos(@PathVariable UUID lojaId, @RequestParam(required = false) String status,
                                    @RequestParam(required = false) String terminal,
                                    @RequestParam(required = false) UUID operadorId,
                                    @RequestParam(defaultValue = "50") int limite,
                                    @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return caixa.listarTurnos(lojaId, status, terminal, operadorId, limite, deslocamento);
    }

    @GetMapping("/turnos/{turnoId}")
    @Operation(summary = "Consulta um turno com saldo, totais de suprimentos e sangrias e sangrias pendentes")
    public Turno turno(@PathVariable UUID lojaId, @PathVariable UUID turnoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return caixa.obterTurno(lojaId, turnoId);
    }

    @GetMapping("/turnos/{turnoId}/conciliacao")
    @Operation(summary = "Composição do numerário esperado do turno (fundo, vendas em dinheiro, suprimentos, sangrias, "
            + "devoluções), sangrias pendentes e totais de cartão e Pix para conferência. Não fecha o turno")
    public Conciliacao conciliacao(@PathVariable UUID lojaId, @PathVariable UUID turnoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return caixa.conciliar(lojaId, turnoId);
    }

    @PostMapping("/turnos/{turnoId}/fechar")
    @Operation(summary = "Fecha o turno do operador da sessão: calcula o esperado, grava o valor contado e a diferença e "
            + "bloqueia novas vendas e movimentos. Diferença acima da tolerância exige justificativa (422 "
            + "JUSTIFICATIVA_OBRIGATORIA); sangria pendente impede o fechamento (409 SANGRIAS_PENDENTES). 201 na primeira "
            + "vez; reenvio com a mesma chaveOperacao devolve 200 com o fechamento original")
    public ResponseEntity<Fechamento> fechar(@PathVariable UUID lojaId, @PathVariable UUID turnoId,
                                             @Valid @RequestBody FechamentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CAIXA_OPERAR);
        var res = caixa.fechar(sessao, turnoId, r.chaveOperacao(), r.valorContado(), r.justificativa());
        return ResponseEntity.status(res.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(res.fechamento());
    }

    @GetMapping("/turnos/{turnoId}/fechamento")
    @Operation(summary = "Consulta o fechamento do turno: esperado, contado, diferença e justificativa")
    public Fechamento fechamento(@PathVariable UUID lojaId, @PathVariable UUID turnoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return caixa.fechamentoDoTurno(lojaId, turnoId);
    }

    @PostMapping("/turnos/{turnoId}/suprimentos")
    @Operation(summary = "Lança um suprimento (entrada de dinheiro) no turno. Só o operador do turno. 201; reenvio com "
            + "a mesma chaveOperacao devolve 200 sem novo lançamento")
    public ResponseEntity<Movimento> suprir(@PathVariable UUID lojaId, @PathVariable UUID turnoId,
                                            @Valid @RequestBody MovimentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CAIXA_OPERAR);
        return resposta(caixa.suprir(sessao, turnoId, r.chaveOperacao(), r.valor(), r.motivo()));
    }

    @PostMapping("/turnos/{turnoId}/sangrias")
    @Operation(summary = "Solicita uma sangria (saída de dinheiro) do turno, com motivo. Até o limite da política é "
            + "lançada na hora (status CONFIRMADO); acima dele fica PENDENTE, sem efeito no saldo, até ser autorizada. "
            + "409 SALDO_CAIXA_INSUFICIENTE se exceder o saldo")
    public ResponseEntity<Movimento> sangrar(@PathVariable UUID lojaId, @PathVariable UUID turnoId,
                                             @Valid @RequestBody MovimentoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CAIXA_OPERAR);
        return resposta(caixa.sangrar(sessao, turnoId, r.chaveOperacao(), r.valor(), r.motivo()));
    }

    @GetMapping("/movimentos")
    @Operation(summary = "Lista movimentos de caixa (filtros: turnoId, status, tipo), do mais recente ao mais antigo. "
            + "Use status=PENDENTE para as sangrias aguardando autorização")
    public List<Movimento> listarMovimentos(@PathVariable UUID lojaId, @RequestParam(required = false) UUID turnoId,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String tipo,
                                            @RequestParam(defaultValue = "50") int limite,
                                            @RequestParam(defaultValue = "0") int deslocamento) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return caixa.listarMovimentos(lojaId, turnoId, status, tipo, limite, deslocamento);
    }

    @GetMapping("/movimentos/{movimentoId}")
    @Operation(summary = "Consulta um movimento: operador, autorizador e saldo antes e depois")
    public Movimento movimento(@PathVariable UUID lojaId, @PathVariable UUID movimentoId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return caixa.obterMovimento(lojaId, movimentoId);
    }

    @PostMapping("/movimentos/{movimentoId}/autorizar")
    @Operation(summary = "Autoriza a sangria pendente: grava o autorizador, lança o impacto no saldo (antes e depois) e "
            + "audita. 200; reenvio devolve a sangria já autorizada sem novo lançamento")
    public Movimento autorizar(@PathVariable UUID lojaId, @PathVariable UUID movimentoId) {
        var sessao = acesso.exigir(lojaId, Permissao.CAIXA_AUTORIZAR);
        return caixa.autorizar(sessao, movimentoId).movimento();
    }

    @PostMapping("/movimentos/{movimentoId}/rejeitar")
    @Operation(summary = "Rejeita a sangria pendente com motivo, sem efeito no saldo")
    public Movimento rejeitar(@PathVariable UUID lojaId, @PathVariable UUID movimentoId,
                              @Valid @RequestBody RejeicaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.CAIXA_AUTORIZAR);
        return caixa.rejeitar(sessao, movimentoId, r.motivo()).movimento();
    }

    private static ResponseEntity<Movimento> resposta(ResultadoMovimento res) {
        return ResponseEntity.status(res.repetido() ? HttpStatus.OK : HttpStatus.CREATED).body(res.movimento());
    }
}
