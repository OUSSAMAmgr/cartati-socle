package com.bankati.user.dto;

import java.util.UUID;

import com.bankati.user.domain.Role;

/**
 * Réponse à une connexion ou à un rafraîchissement de session.
 *
 * @param accessToken            JWT RS256 à envoyer dans {@code Authorization: Bearer ...} (15 min)
 * @param refreshToken           jeton opaque à usage unique pour obtenir une nouvelle paire (POST /api/auth/refresh)
 * @param tokenType              toujours {@code Bearer}
 * @param expiresIn              durée de vie de l'access token, en secondes
 * @param passwordChangeRequired si vrai, l'access token ne porte aucun rôle : seul le changement de mot de passe
 *                               est possible, puis un rafraîchissement donne un jeton complet
 */
public record LoginResponse(
        UUID userId,
        Role role,
        boolean passwordChangeRequired,
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn
) {
}
