package com.bankati.user.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Réponse au format OAuth 2.0 (RFC 6749 §5.1), lue par ServiceTokenProvider de cartati-commons. */
public record ServiceTokenResponse(
        @JsonProperty("access_token") String accessToken,
        @JsonProperty("token_type") String tokenType,
        @JsonProperty("expires_in") long expiresIn
) {
}
