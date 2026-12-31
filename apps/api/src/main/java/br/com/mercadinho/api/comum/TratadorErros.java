package br.com.mercadinho.api.comum;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class TratadorErros {

    record ErroLojaObrigatoria(String codigo, String mensagem, java.util.List<br.com.mercadinho.api.acesso.LojaObrigatoriaException.LojaOpcao> lojas) {
    }

    @ExceptionHandler(br.com.mercadinho.api.acesso.LojaObrigatoriaException.class)
    ResponseEntity<ErroLojaObrigatoria> lojaObrigatoria(br.com.mercadinho.api.acesso.LojaObrigatoriaException e) {
        return ResponseEntity.status(e.status()).body(new ErroLojaObrigatoria(e.codigo(), e.getMessage(), e.lojas()));
    }

    @ExceptionHandler(br.com.mercadinho.api.acesso.MuitasTentativasException.class)
    ResponseEntity<ErroResposta> muitasTentativas(br.com.mercadinho.api.acesso.MuitasTentativasException e) {
        return ResponseEntity.status(e.status()).header("Retry-After", Long.toString(e.segundos()))
                .body(new ErroResposta(e.codigo(), e.getMessage()));
    }

    @ExceptionHandler(NegocioException.class)
    ResponseEntity<ErroResposta> negocio(NegocioException e) {
        return ResponseEntity.status(e.status()).body(new ErroResposta(e.codigo(), e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErroResposta> validacao(MethodArgumentNotValidException e) {
        String campos = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + ": " + f.getDefaultMessage())
                .sorted()
                .reduce((a, b) -> a + "; " + b)
                .orElse("dados inválidos");
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErroResposta("REQUISICAO_INVALIDA", campos));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErroResposta> corpoIlegivel(HttpMessageNotReadableException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErroResposta("REQUISICAO_INVALIDA", "Corpo da requisição inválido."));
    }

    /**
     * Parâmetro obrigatório ausente ou com formato inválido: 400 explicado, dizendo qual parâmetro. Sem este tratador a
     * resposta seria a genérica de {@link ErroController}.
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ErroResposta> parametroAusente(MissingServletRequestParameterException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErroResposta("REQUISICAO_INVALIDA", "Informe o parâmetro " + e.getParameterName() + "."));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ErroResposta> parametroInvalido(MethodArgumentTypeMismatchException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ErroResposta("REQUISICAO_INVALIDA", "O valor do parâmetro " + e.getName() + " é inválido."));
    }
}
