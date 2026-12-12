package com.bankati.user.web;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.bankati.user.dto.ChangePasswordRequest;
import com.bankati.user.dto.LoginRequest;
import com.bankati.user.dto.LoginResponse;
import com.bankati.user.dto.RefreshTokenRequest;
import com.bankati.user.dto.ServiceTokenResponse;
import com.bankati.user.security.CurrentUserProvider;
import com.bankati.user.service.AuthService;
import com.bankati.user.token.ServiceTokenService;
import com.bankati.user.token.TokenService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/api/auth")
@Tag(name = "Authentification")
public class AuthController {

    private final AuthService authService;
    private final TokenService tokenService;
    private final CurrentUserProvider currentUserProvider;
    private final ServiceTokenService serviceTokenService;

    public AuthController(AuthService authService, TokenService tokenService,
                          CurrentUserProvider currentUserProvider, ServiceTokenService serviceTokenService) {
        this.authService = authService;
        this.tokenService = tokenService;
        this.currentUserProvider = currentUserProvider;
        this.serviceTokenService = serviceTokenService;
    }

    @PostMapping("/login")
    @Operation(summary = "Se connecter (numéro de téléphone et mot de passe) : access token JWT + refresh token")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    @PostMapping("/refresh")
    @Operation(summary = "Échanger un refresh token (usage unique) contre une nouvelle paire de jetons")
    public LoginResponse refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return tokenService.refresh(request.refreshToken());
    }

    /**
     * Jeton de service (OAuth 2.0 client credentials, formulaire application/x-www-form-urlencoded).
     * Appelé par ServiceTokenProvider (cartati-commons) des services, jamais par un navigateur.
     */
    @PostMapping(value = "/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    @Operation(summary = "Obtenir un jeton de service (client credentials) pour les appels entre services")
    public ServiceTokenResponse serviceToken(@RequestParam("grant_type") String grantType,
                                             @RequestParam("client_id") String clientId,
                                             @RequestParam("client_secret") String clientSecret) {
        return serviceTokenService.issue(grantType, clientId, clientSecret);
    }

    @PostMapping("/logout")
    @Operation(summary = "Se déconnecter : révoque le refresh token")
    public ResponseEntity<Void> logout(@Valid @RequestBody RefreshTokenRequest request) {
        tokenService.revoke(request.refreshToken());
        return ResponseEntity.noContent().build();
    }

    /**
     * Seul endpoint accessible avec un jeton de mot de passe provisoire (sans rôle : voir
     * cartati.security.authenticated-paths). Il n'utilise donc pas CurrentUserProvider.resolve(), qui refuse ces
     * utilisateurs. Le mot de passe actuel est revérifié. Ensuite, POST /api/auth/refresh donne un jeton avec rôle.
     */
    @PostMapping("/change-password")
    @Operation(summary = "Changer son mot de passe (obligatoire à la première connexion)")
    public ResponseEntity<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        authService.changePassword(currentUserProvider.currentUserId(), request);
        return ResponseEntity.noContent().build();
    }
}
