package com.bankati.user.config;

import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;

/**
 * Documentation OpenAPI : http://localhost:8081/swagger-ui.html (bouton « Authorize » : coller l'accessToken).
 */
@Configuration
@OpenAPIDefinition(
        info = @Info(title = "CARTATI - User Service", version = "0.2.0",
                description = "Utilisateurs de la plateforme et émission des JWT RS256"),
        security = @SecurityRequirement(name = "bearerAuth"))
@SecurityScheme(name = "bearerAuth", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
public class OpenApiConfig {
}
