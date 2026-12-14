package br.com.mercadinho.api.configuracao;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.configuracao.ConfiguracaoService.Configuracao;
import br.com.mercadinho.api.configuracao.ConfiguracaoService.Loja;
import br.com.mercadinho.api.configuracao.ConfiguracaoService.MeioPagamento;
import br.com.mercadinho.api.configuracao.ConfiguracaoService.Politica;
import br.com.mercadinho.api.configuracao.ConfiguracaoService.PoliticaPedido;
import br.com.mercadinho.api.configuracao.ConfiguracaoService.Terminal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Configuração da loja (CFG-01). Consultar vale para quem opera PDV, caixa ou estoque (os clientes precisam das
 * regras vigentes); alterar exige LOJA_CONFIGURAR. A loja da sessão deve ser a da rota.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/configuracao")
@Tag(name = "Configuração da loja")
public class ConfiguracaoController {

    public record PoliticaRequisicao(
            @PositiveOrZero int versao,
            @NotNull BigDecimal descontoLimitePercentual,
            @NotNull BigDecimal sangriaLimite,
            BigDecimal estornoLimite,
            BigDecimal ajusteLimite,
            int fiadoPrazoDias,
            boolean exigirTerminalCadastrado) {
    }

    public record ExcedenteFiadoRequisicao(@Size(max = 20) String excedente) {
    }

    public record ExcedenteFiadoResposta(String excedente) {
    }

    public record LojaRequisicao(@NotBlank @Size(max = 120) String nome) {
    }

    public record MeioRequisicao(boolean ativo) {
    }

    public record TerminalNovoRequisicao(@NotBlank @Size(max = 40) String codigo, @NotBlank @Size(max = 80) String nome) {
    }

    public record TerminalAlteracaoRequisicao(@NotBlank @Size(max = 80) String nome, boolean ativo) {
    }

    private static final Set<Permissao> LEITURA = Set.of(Permissao.LOJA_CONFIGURAR, Permissao.PDV_OPERAR,
            Permissao.CAIXA_OPERAR, Permissao.CAIXA_AUTORIZAR, Permissao.ESTOQUE_MOVIMENTAR, Permissao.AJUSTE_APROVAR,
            Permissao.ESTORNO_APROVAR, Permissao.RELATORIO_CONSULTAR);

    private final Acesso acesso;
    private final ConfiguracaoService configuracao;

    public ConfiguracaoController(Acesso acesso, ConfiguracaoService configuracao) {
        this.acesso = acesso;
        this.configuracao = configuracao;
    }

    @GetMapping
    @Operation(summary = "Loja, política (alçadas e prazo de fiado), meios de pagamento e terminais vigentes. Loja sem "
            + "política gravada devolve os valores padrão com versao 0")
    public Configuracao obter(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return configuracao.obter(lojaId);
    }

    @PutMapping("/loja")
    @Operation(summary = "Altera o nome da loja (auditado)")
    public Loja renomear(@PathVariable UUID lojaId, @Valid @RequestBody LojaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return configuracao.renomear(sessao, r.nome());
    }

    @PutMapping("/politica")
    @Operation(summary = "Grava a política da loja: limite de desconto sem aprovação (% do subtotal), limite de sangria "
            + "sem autorização, alçada superior de estorno e de ajuste (nulo = sem alçada), prazo padrão do fiado (15 ou "
            + "30 dias) e exigência de terminal cadastrado. `versao` é a que o cliente leu: versão velha dá 409 "
            + "VERSAO_DESATUALIZADA. Vale para operações futuras; o que já foi registrado mantém a regra do seu registro. "
            + "Auditado com o valor anterior e o novo")
    public Politica atualizarPolitica(@PathVariable UUID lojaId, @Valid @RequestBody PoliticaRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return configuracao.atualizarPolitica(sessao, new PoliticaPedido(r.versao(), r.descontoLimitePercentual(),
                r.sangriaLimite(), r.estornoLimite(), r.ajusteLimite(), r.fiadoPrazoDias(), r.exigirTerminalCadastrado()));
    }

    @GetMapping("/politica-devolucao-fiado")
    @Operation(summary = "Política aprovada pela loja para o excedente da devolução de fiado parcialmente pago "
            + "(excedente nulo = ainda não aprovada: a devolução que gerar excedente é recusada)")
    public ExcedenteFiadoResposta excedenteFiado(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return new ExcedenteFiadoResposta(configuracao.excedenteDevolucaoFiado(lojaId));
    }

    @PutMapping("/politica-devolucao-fiado")
    @Operation(summary = "Grava a política do excedente da devolução de fiado: RESTITUIR devolve ao cliente, pelos meios em "
            + "que ele pagou, o que passar do saldo em aberto; nulo retira a política. Vale para devoluções futuras. "
            + "Auditado com o valor anterior e o novo")
    public ExcedenteFiadoResposta definirExcedenteFiado(@PathVariable UUID lojaId,
                                                        @Valid @RequestBody ExcedenteFiadoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return new ExcedenteFiadoResposta(configuracao.definirExcedenteDevolucaoFiado(sessao, r.excedente()));
    }

    @PutMapping("/meios-pagamento/{meio}")
    @Operation(summary = "Habilita ou desabilita um meio de pagamento (DINHEIRO, CARTAO_DEBITO, CARTAO_CREDITO, PIX) para "
            + "vendas futuras. A loja mantém ao menos um meio habilitado (409 ULTIMO_MEIO_ATIVO)")
    public List<MeioPagamento> definirMeio(@PathVariable UUID lojaId, @PathVariable String meio,
                                           @RequestBody MeioRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return configuracao.definirMeio(sessao, meio, r.ativo());
    }

    @PostMapping("/terminais")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Cadastra um terminal da loja. Código único por loja, sem diferenciar maiúsculas (409 TERMINAL_DUPLICADO)")
    public Terminal criarTerminal(@PathVariable UUID lojaId, @Valid @RequestBody TerminalNovoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return configuracao.criarTerminal(sessao, r.codigo(), r.nome());
    }

    @PutMapping("/terminais/{terminalId}")
    @Operation(summary = "Altera nome e situação do terminal. Desativar impede novas aberturas de turno, sem encerrar "
            + "o turno aberto")
    public Terminal atualizarTerminal(@PathVariable UUID lojaId, @PathVariable UUID terminalId,
                                      @Valid @RequestBody TerminalAlteracaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return configuracao.atualizarTerminal(sessao, terminalId, r.nome(), r.ativo());
    }
}
