package com.cartati.commons.error;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.exc.MismatchedInputException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Base du GlobalExceptionHandler de chaque service. Chaque service la reprend ainsi :
 * <pre>
 * &#64;RestControllerAdvice
 * public class GlobalExceptionHandler extends CartatiExceptionHandler { }
 * </pre>
 * Toutes les erreurs deviennent un ProblemDetail avec un {@code code} stable :
 * <ul>
 *   <li>{@link BusinessException} : son code et son statut ;</li>
 *   <li>Bean Validation : 400 {@code VALIDATION_ERROR} + détail par champ ;</li>
 *   <li>JSON illisible ou mal typé (ex. montant {@code 12.5} au lieu d'un entier en centimes) :
 *       400 {@code MALFORMED_REQUEST} avec le champ fautif ;</li>
 *   <li>le reste : 500 {@code INTERNAL_ERROR}, sans détail technique.</li>
 * </ul>
 * Les erreurs standard de Spring MVC (404, 405, 415...) gardent leur statut grâce à l'héritage.
 */
public abstract class CartatiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(CartatiExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ProblemDetail> handleBusiness(BusinessException ex) {
        log.info("Erreur métier {} : {}", ex.getCode(), ex.getMessage());
        return ResponseEntity.status(ex.getStatus()).body(ProblemDetails.of(ex));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> handleUnexpected(Exception ex) {
        log.error("Erreur inattendue", ex);
        return ResponseEntity.internalServerError()
                .body(ProblemDetails.of(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Erreur interne"));
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        Map<String, String> errors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));

        ProblemDetail problem = ProblemDetails.of(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Données invalides");
        problem.setProperty("errors", errors);
        return ResponseEntity.badRequest().body(problem);
    }

    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
                                                                  HttpHeaders headers, HttpStatusCode status,
                                                                  WebRequest request) {
        ProblemDetail problem;
        if (ex.getCause() instanceof MismatchedInputException mismatch && !mismatch.getPath().isEmpty()) {
            String field = mismatch.getPath().stream()
                    .map(ref -> ref.getFieldName() != null ? ref.getFieldName() : "[" + ref.getIndex() + "]")
                    .collect(Collectors.joining("."));
            String expected = mismatch.getTargetType() == null ? "?" : mismatch.getTargetType().getSimpleName();
            problem = ProblemDetails.of(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST",
                    "Champ '" + field + "' invalide : type attendu " + expected
                            + " (les montants sont des entiers en centimes)");
            problem.setProperty("field", field);
        } else {
            problem = ProblemDetails.of(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "Corps de requête illisible");
        }
        return ResponseEntity.badRequest().body(problem);
    }
}
