package br.com.mercadinho.api.relatorio;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.acesso.SessaoUsuario;
import br.com.mercadinho.api.auditoria.AuditoriaService;
import br.com.mercadinho.api.comum.NegocioException;
import br.com.mercadinho.api.relatorio.RelatorioService.RelatorioEstoque;
import br.com.mercadinho.api.relatorio.RelatorioService.RelatorioFechamentos;
import br.com.mercadinho.api.relatorio.RelatorioService.RelatorioVendas;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Relatórios de operação. Tudo exige RELATORIO_CONSULTAR na loja da sessão (Gerente e Administrador). A exportação
 * CSV é auditada (quem, qual relatório e qual período), porque leva dados da loja para fora do sistema.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/relatorios")
@Tag(name = "Relatórios")
public class RelatorioController {

    static final MediaType CSV = new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8);

    private final Acesso acesso;
    private final RelatorioService relatorios;
    private final AuditoriaService auditoria;

    public RelatorioController(Acesso acesso, RelatorioService relatorios, AuditoriaService auditoria) {
        this.acesso = acesso;
        this.relatorios = relatorios;
        this.auditoria = auditoria;
    }

    // ---------- vendas ----------

    @GetMapping("/vendas")
    @Operation(summary = "Vendas, devoluções e líquido no período (datas inclusivas, fuso da loja), por meio de pagamento "
            + "e por dia. Devolução e cancelamento entram pela data do evento")
    public RelatorioVendas vendas(@PathVariable UUID lojaId,
                                  @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
                                  @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate) {
        acesso.exigir(lojaId, Permissao.RELATORIO_CONSULTAR);
        return relatorios.vendas(lojaId, de, ate);
    }

    @GetMapping("/vendas/csv")
    @Operation(summary = "Exporta o relatório de vendas em CSV (visao=DIA ou MEIO), com linha de total")
    public ResponseEntity<byte[]> vendasCsv(@PathVariable UUID lojaId,
                                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
                                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate,
                                            @RequestParam(defaultValue = "DIA") String visao) {
        SessaoUsuario sessao = acesso.exigir(lojaId, Permissao.RELATORIO_CONSULTAR);
        boolean porMeio = "MEIO".equalsIgnoreCase(visao);
        if (!porMeio && !"DIA".equalsIgnoreCase(visao)) {
            throw new NegocioException(HttpStatus.BAD_REQUEST, "VISAO_INVALIDA", "A visão deve ser DIA ou MEIO.");
        }
        RelatorioVendas r = relatorios.vendas(lojaId, de, ate);
        Csv csv = new Csv();
        int linhas;
        if (porMeio) {
            csv.linha("meio", "recebido", "restituido", "liquido");
            r.porMeio().forEach(m -> csv.linha(m.meio(), m.recebido(), m.restituido(), m.liquido()));
            csv.linha("TOTAL", r.porMeio().stream().map(m -> m.recebido()).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add),
                    r.porMeio().stream().map(m -> m.restituido()).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add),
                    r.porMeio().stream().map(m -> m.liquido()).reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add));
            linhas = r.porMeio().size();
        } else {
            csv.linha("dia", "vendas", "vendido", "devolvido", "liquido");
            r.porDia().forEach(d -> csv.linha(d.dia(), d.quantidadeVendas(), d.vendido(), d.devolvido(), d.liquido()));
            csv.linha("TOTAL", r.totais().quantidadeVendas(), r.totais().vendido(), r.totais().devolvido(), r.totais().liquido());
            linhas = r.porDia().size();
        }
        auditarExportacao(sessao, "VENDAS_" + (porMeio ? "MEIO" : "DIA"), "periodo=" + de + ".." + ate + " linhas=" + linhas);
        return arquivo(csv, "vendas-" + (porMeio ? "por-meio-" : "por-dia-") + de + "_a_" + ate + ".csv");
    }

    // ---------- estoque ----------

    @GetMapping("/estoque")
    @Operation(summary = "Posição atual de estoque por produto (saldo = soma dos movimentos), com valor a preço de venda")
    public RelatorioEstoque estoque(@PathVariable UUID lojaId, @RequestParam(required = false) String q,
                                    @RequestParam(defaultValue = "false") boolean incluirInativos) {
        acesso.exigir(lojaId, Permissao.RELATORIO_CONSULTAR);
        return relatorios.estoque(lojaId, q, incluirInativos);
    }

    @GetMapping("/estoque/csv")
    @Operation(summary = "Exporta a posição de estoque em CSV, com linha de total")
    public ResponseEntity<byte[]> estoqueCsv(@PathVariable UUID lojaId, @RequestParam(required = false) String q,
                                             @RequestParam(defaultValue = "false") boolean incluirInativos) {
        SessaoUsuario sessao = acesso.exigir(lojaId, Permissao.RELATORIO_CONSULTAR);
        RelatorioEstoque r = relatorios.estoque(lojaId, q, incluirInativos);
        Csv csv = new Csv().linha("sku", "descricao", "unidade", "ativo", "saldo", "preco_atual", "valor_venda");
        r.itens().forEach(i -> csv.linha(i.sku(), i.descricao(), i.unidade(), i.ativo() ? "SIM" : "NAO", i.saldo(),
                i.precoAtual(), i.valorVenda()));
        csv.linha("TOTAL", "", "", "", "", "", r.totais().valorVenda());
        auditarExportacao(sessao, "ESTOQUE", "linhas=" + r.itens().size());
        return arquivo(csv, "estoque-" + r.posicaoEm().toLocalDate() + ".csv");
    }

    // ---------- fechamentos ----------

    @GetMapping("/fechamentos")
    @Operation(summary = "Fechamentos de turno do período (pela data do fechamento): esperado, contado, diferença e "
            + "cartão/Pix para conferência. `turnosAbertos` conta turnos ainda sem fechamento")
    public RelatorioFechamentos fechamentos(@PathVariable UUID lojaId,
                                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
                                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate) {
        acesso.exigir(lojaId, Permissao.RELATORIO_CONSULTAR);
        return relatorios.fechamentos(lojaId, de, ate);
    }

    @GetMapping("/fechamentos/csv")
    @Operation(summary = "Exporta os fechamentos de turno em CSV, com linha de total")
    public ResponseEntity<byte[]> fechamentosCsv(@PathVariable UUID lojaId,
                                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
                                                 @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate) {
        SessaoUsuario sessao = acesso.exigir(lojaId, Permissao.RELATORIO_CONSULTAR);
        RelatorioFechamentos r = relatorios.fechamentos(lojaId, de, ate);
        Csv csv = new Csv().linha("fechado_em", "terminal", "operador", "fundo_inicial", "vendas_dinheiro", "suprimentos",
                "sangrias", "devolucoes", "recebimentos", "esperado", "contado", "diferenca", "justificativa", "cartao_debito",
                "cartao_credito", "pix");
        r.fechamentos().forEach(f -> csv.linha(f.fechadoEm(), f.terminal(), f.operador(), f.fundoInicial(),
                f.vendasDinheiro(), f.suprimentos(), f.sangrias(), f.devolucoes(), f.recebimentos(), f.esperado(), f.contado(),
                f.diferenca(), f.justificativa(), f.cartaoDebito(), f.cartaoCredito(), f.pix()));
        var t = r.totais();
        csv.linha("TOTAL", "", "", "", t.vendasDinheiro(), "", "", "", "", t.esperado(), t.contado(), t.diferenca(), "",
                t.cartaoDebito(), t.cartaoCredito(), t.pix());
        auditarExportacao(sessao, "FECHAMENTOS", "periodo=" + de + ".." + ate + " linhas=" + r.fechamentos().size());
        return arquivo(csv, "fechamentos-" + de + "_a_" + ate + ".csv");
    }

    // ---------- apoio ----------

    private void auditarExportacao(SessaoUsuario sessao, String relatorio, String detalhe) {
        auditoria.registrar(sessao.lojaId(), sessao.usuarioId(), "RELATORIO_EXPORTADO", "RELATORIO", relatorio, detalhe);
    }

    private static ResponseEntity<byte[]> arquivo(Csv csv, String nome) {
        return ResponseEntity.ok()
                .contentType(CSV)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(nome).build().toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(csv.bytes());
    }
}
