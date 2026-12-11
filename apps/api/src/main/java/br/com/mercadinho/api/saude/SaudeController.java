package br.com.mercadinho.api.saude;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Endpoint público de saúde usado pelos clientes e pelo ambiente local para
 * confirmar que API e banco estão acessíveis. Não expõe dados de loja.
 */
@RestController
@RequestMapping("/api/v1/saude")
@Tag(name = "Saúde")
public class SaudeController {

    private final JdbcTemplate jdbc;

    public SaudeController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    @Operation(summary = "Informa o estado da API e do banco de dados")
    public ResponseEntity<SaudeResposta> consultar() {
        boolean bancoOk = bancoDisponivel();
        SaudeResposta corpo = new SaudeResposta(
                bancoOk ? "UP" : "DEGRADED",
                bancoOk ? "UP" : "DOWN");
        return ResponseEntity
                .status(bancoOk ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .body(corpo);
    }

    private boolean bancoDisponivel() {
        try {
            Integer um = jdbc.queryForObject("select 1", Integer.class);
            return um != null && um == 1;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
