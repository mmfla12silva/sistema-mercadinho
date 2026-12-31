package br.com.mercadinho.api.configuracao;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.configuracao.ConfiguracaoService.CalendarioLoja;
import br.com.mercadinho.api.configuracao.ConfiguracaoService.Configuracao;
import br.com.mercadinho.api.configuracao.ConfiguracaoService.DiaSemExpediente;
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
import java.time.LocalDate;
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

    public record CalendarioRequisicao(@Valid List<DataSemExpedienteRequisicao> datas, List<Integer> diasSemana) {
    }

    public record DataSemExpedienteRequisicao(@NotNull LocalDate data, @NotBlank @Size(max = 80) String descricao) {
    }

    public record IdentificacaoRequisicao(BigDecimal valorMinimo) {
    }

    public record IdentificacaoResposta(BigDecimal valorMinimo) {
    }

    public record LojaRequisicao(@NotBlank @Size(max = 120) String nome) {
    }

    public record FusoRequisicao(@NotBlank @Size(max = 64) String fuso) {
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

    @PutMapping("/fuso")
    @Operation(summary = "Altera o fuso horário da loja (um dos fusos do Brasil; 400 FUSO_INVALIDO). Define o dia de vendas, "
            + "relatórios, vencimentos e validade, inclusive na consulta de datas passadas; fechamentos já gravados não mudam. "
            + "Auditado")
    public Loja definirFuso(@PathVariable UUID lojaId, @Valid @RequestBody FusoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return configuracao.definirFuso(sessao, r.fuso());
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
    @Operation(summary = "Política da loja para o excedente da devolução de fiado parcialmente pago "
            + "(sem outra gravada, vale RESTITUIR, a recomendação padrão aprovada)")
    public ExcedenteFiadoResposta excedenteFiado(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return new ExcedenteFiadoResposta(configuracao.excedenteDevolucaoFiado(lojaId));
    }

    @PutMapping("/politica-devolucao-fiado")
    @Operation(summary = "Grava a política do excedente da devolução de fiado: RESTITUIR devolve ao cliente, pelos meios em "
            + "que ele pagou, o que passar do saldo em aberto; nulo volta ao padrão (RESTITUIR). Vale para devoluções futuras. "
            + "Auditado com o valor anterior e o novo")
    public ExcedenteFiadoResposta definirExcedenteFiado(@PathVariable UUID lojaId,
                                                        @Valid @RequestBody ExcedenteFiadoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return new ExcedenteFiadoResposta(configuracao.definirExcedenteDevolucaoFiado(sessao, r.excedente()));
    }

    @GetMapping("/calendario-expediente")
    @Operation(summary = "Dias sem expediente cadastrados pela loja (feriados municipais e dias da semana ISO, 1 = segunda "
            + "a 6 = sábado), além de domingos e feriados nacionais, que já valem sem cadastro")
    public CalendarioLoja calendario(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return configuracao.calendario(lojaId);
    }

    @PutMapping("/calendario-expediente")
    @Operation(summary = "Substitui o calendário de expediente da loja. O vencimento do fiado que cai em dia sem expediente "
            + "passa para o próximo dia com expediente. Vale para vencimentos futuros; títulos já emitidos mantêm a data. "
            + "A loja mantém ao menos um dia da semana aberto (400 CALENDARIO_INVALIDO). Auditado")
    public CalendarioLoja definirCalendario(@PathVariable UUID lojaId, @Valid @RequestBody CalendarioRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        List<DiaSemExpediente> datas = r.datas() == null ? List.of() : r.datas().stream()
                .map(d -> new DiaSemExpediente(d.data(), d.descricao())).toList();
        return configuracao.definirCalendario(sessao, datas, r.diasSemana());
    }

    @GetMapping("/politica-identificacao")
    @Operation(summary = "Valor a partir do qual a venda exige cliente identificado (nulo = identificação opcional fora "
            + "do fiado, o padrão aprovado)")
    public IdentificacaoResposta identificacao(@PathVariable UUID lojaId) {
        acesso.exigirAlguma(lojaId, LEITURA);
        return new IdentificacaoResposta(configuracao.identificacaoValorMinimo(lojaId));
    }

    @PutMapping("/politica-identificacao")
    @Operation(summary = "Grava o valor a partir do qual a venda exige cliente identificado e com cadastro válido (400 "
            + "CLIENTE_OBRIGATORIO_POR_VALOR na venda sem cliente); nulo volta ao padrão (opcional). Vale para vendas "
            + "futuras. Auditado com o valor anterior e o novo")
    public IdentificacaoResposta definirIdentificacao(@PathVariable UUID lojaId, @RequestBody IdentificacaoRequisicao r) {
        var sessao = acesso.exigir(lojaId, Permissao.LOJA_CONFIGURAR);
        return new IdentificacaoResposta(configuracao.definirIdentificacaoValorMinimo(sessao, r.valorMinimo()));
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
