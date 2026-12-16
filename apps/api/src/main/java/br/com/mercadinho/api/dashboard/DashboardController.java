package br.com.mercadinho.api.dashboard;

import br.com.mercadinho.api.acesso.Acesso;
import br.com.mercadinho.api.acesso.Permissao;
import br.com.mercadinho.api.dashboard.DashboardService.Dashboard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Dashboard gerencial (REL-02). Exige RELATORIO_CONSULTAR na loja da sessão, a mesma permissão dos relatórios de
 * origem; consulta por outra loja é negada e auditada em {@link Acesso}. A resposta nunca é guardada em cache.
 */
@RestController
@RequestMapping("/api/v1/lojas/{lojaId}/dashboard")
@Tag(name = "Dashboard")
public class DashboardController {

    private final Acesso acesso;
    private final DashboardService dashboard;

    public DashboardController(Acesso acesso, DashboardService dashboard) {
        this.acesso = acesso;
        this.dashboard = dashboard;
    }

    @GetMapping
    @Operation(summary = "Indicadores gerenciais da loja no período (datas inclusivas, fuso da loja): vendas, caixa, estoque e "
            + "financeiro, cada um com fórmula, fonte, referência, estado (DISPONIVEL, SEM_DADOS ou INDISPONIVEL) e o relatório "
            + "de origem. Inclui conferências entre as fontes e o horário da consulta")
    public ResponseEntity<Dashboard> consultar(@PathVariable UUID lojaId,
                                               @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate de,
                                               @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate ate) {
        acesso.exigir(lojaId, Permissao.RELATORIO_CONSULTAR);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(dashboard.consultar(lojaId, de, ate));
    }
}
