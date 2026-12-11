package com.cartati.commons.security;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.firewall.RequestRejectedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.cartati.commons.error.ProblemDetails;

/**
 * Un refus de {@code @PreAuthorize} est levé DANS le contrôleur : sans ce conseil, le
 * {@code @ExceptionHandler(Exception.class)} du service le transformerait en 500. Priorité maximale pour passer
 * avant le GlobalExceptionHandler de chaque service.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SecurityProblemAdvice {

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ProblemDetail> accessDenied(AccessDeniedException ex) {
        ProblemDetail problem = CartatiJwt.forbidden(SecurityContextHolder.getContext().getAuthentication());
        return ResponseEntity.status(problem.getStatus()).body(problem);
    }

    /** En-tête refusé par le pare-feu HTTP (ex. saut de ligne : injection dans les logs) lu par le contrôleur. */
    @ExceptionHandler(RequestRejectedException.class)
    public ResponseEntity<ProblemDetail> rejected(RequestRejectedException ex) {
        return ResponseEntity.badRequest()
                .body(ProblemDetails.of(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "Requête refusée"));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ProblemDetail> unauthenticated(AuthenticationException ex) {
        return ResponseEntity.status(401).header("WWW-Authenticate", "Bearer").body(CartatiJwt.unauthenticated());
    }
}
