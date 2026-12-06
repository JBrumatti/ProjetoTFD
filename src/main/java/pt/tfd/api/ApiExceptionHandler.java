package pt.tfd.api;

import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import pt.tfd.domain.exception.AccountNotFoundException;
import pt.tfd.domain.exception.InsufficientFundsException;
import pt.tfd.domain.exception.InsufficientSharesException;
import pt.tfd.domain.exception.InvalidQuantityException;
import pt.tfd.domain.exception.RequestIdConflictException;
import pt.tfd.domain.exception.ShardUnavailableException;
import pt.tfd.domain.exception.TradingException;
import pt.tfd.domain.exception.UnknownSymbolException;
import pt.tfd.domain.exception.WrongShardException;

/**
 * Traduz as recusas em respostas HTTP distintas (I20), no formato Problem Details (RFC 9457)
 * com um campo {@code code} estável para os clientes.
 *
 * <table>
 *   <tr><th>Situação</th><th>HTTP</th><th>code</th></tr>
 *   <tr><td>Conta inexistente</td><td>404</td><td>ACCOUNT_NOT_FOUND</td></tr>
 *   <tr><td>Símbolo inválido</td><td>400</td><td>INVALID_SYMBOL</td></tr>
 *   <tr><td>Quantidade inválida</td><td>400</td><td>INVALID_QUANTITY</td></tr>
 *   <tr><td>Saldo insuficiente</td><td>422</td><td>INSUFFICIENT_FUNDS</td></tr>
 *   <tr><td>Posição insuficiente</td><td>422</td><td>INSUFFICIENT_SHARES</td></tr>
 *   <tr><td>Conflito de requestId</td><td>409</td><td>REQUEST_ID_CONFLICT</td></tr>
 *   <tr><td>Shard indisponível</td><td>503</td><td>SHARD_UNAVAILABLE</td></tr>
 *   <tr><td>Conta de outro shard (não devia acontecer: o pedido é reencaminhado)</td><td>421</td><td>WRONG_SHARD</td></tr>
 * </table>
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    /** 421: o pedido chegou a uma réplica que não serve a conta. */
    private static final HttpStatusCode MISDIRECTED_REQUEST = HttpStatusCode.valueOf(421);

    private static final Map<Class<? extends TradingException>, ErrorKind> KINDS = Map.of(
            AccountNotFoundException.class, new ErrorKind(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND"),
            UnknownSymbolException.class, new ErrorKind(HttpStatus.BAD_REQUEST, "INVALID_SYMBOL"),
            InvalidQuantityException.class, new ErrorKind(HttpStatus.BAD_REQUEST, "INVALID_QUANTITY"),
            InsufficientFundsException.class, new ErrorKind(HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_FUNDS"),
            InsufficientSharesException.class, new ErrorKind(HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_SHARES"),
            RequestIdConflictException.class, new ErrorKind(HttpStatus.CONFLICT, "REQUEST_ID_CONFLICT"),
            ShardUnavailableException.class, new ErrorKind(HttpStatus.SERVICE_UNAVAILABLE, "SHARD_UNAVAILABLE"),
            WrongShardException.class, new ErrorKind(MISDIRECTED_REQUEST, "WRONG_SHARD"));

    /** Pausa sugerida ao cliente antes de repetir um pedido recusado com 503. */
    static final String RETRY_AFTER_SECONDS = "1";

    @ExceptionHandler(TradingException.class)
    ResponseEntity<ProblemDetail> handleTrading(TradingException e) {
        ErrorKind kind = KINDS.get(e.getClass());
        if (kind == null) {
            throw new IllegalStateException("Erro de aplicação sem mapeamento HTTP: " + e.getClass(), e);
        }
        var response = ResponseEntity.status(kind.status());
        if (e instanceof ShardUnavailableException) {
            response.header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS);
        }
        return response.body(problem(kind.status(), kind.code(), e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ProblemDetail> handleValidation(MethodArgumentNotValidException e) {
        FieldError field = e.getBindingResult().getFieldError();
        String name = field == null ? "" : field.getField();
        String code = switch (name) {
            case "symbol" -> "INVALID_SYMBOL";
            case "quantity" -> "INVALID_QUANTITY";
            case "requestId" -> "INVALID_REQUEST_ID";
            default -> "INVALID_REQUEST";
        };
        String detail = field == null ? "Pedido inválido" : name + ": " + field.getDefaultMessage();
        return ResponseEntity.badRequest().body(problem(HttpStatus.BAD_REQUEST, code, detail));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> handleMalformed(Exception e) {
        return ResponseEntity.badRequest()
                .body(problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Pedido mal formado"));
    }

    private static ProblemDetail problem(HttpStatusCode status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return problem;
    }

    private record ErrorKind(HttpStatusCode status, String code) {
    }
}
