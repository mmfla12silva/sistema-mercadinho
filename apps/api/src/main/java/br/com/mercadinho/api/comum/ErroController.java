package br.com.mercadinho.api.comum;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.web.servlet.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Resposta dos erros que o contêiner redireciona para {@code /error} (rota inexistente, método ou tipo de conteúdo não
 * suportado e falhas sem tratamento): mantém o status real no formato {@link ErroResposta}, sem detalhes internos. A
 * exceção em si continua registrada no log pelo servidor.
 */
@Hidden
@RestController
public class ErroController implements ErrorController {

    @RequestMapping("${server.error.path:/error}")
    public ResponseEntity<ErroResposta> erro(HttpServletRequest request) {
        // sem o atributo, alguém pediu /error diretamente: a rota não existe para o cliente
        HttpStatus status = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer codigo
                && HttpStatus.resolve(codigo) != null ? HttpStatus.valueOf(codigo) : HttpStatus.NOT_FOUND;
        ErroResposta corpo = switch (status) {
            case NOT_FOUND -> new ErroResposta("ROTA_NAO_ENCONTRADA", "Endereço não encontrado.");
            case METHOD_NOT_ALLOWED -> new ErroResposta("METODO_NAO_PERMITIDO", "Operação não permitida neste endereço.");
            case UNSUPPORTED_MEDIA_TYPE -> new ErroResposta("TIPO_NAO_SUPORTADO", "Tipo de conteúdo não suportado.");
            default -> status.is4xxClientError()
                    ? new ErroResposta("REQUISICAO_INVALIDA", "Requisição inválida.")
                    : new ErroResposta("ERRO_INTERNO", "Não foi possível concluir a operação. Tente de novo.");
        };
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(corpo);
    }
}
