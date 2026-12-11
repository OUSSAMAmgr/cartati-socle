package com.bankati.user.token;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.bankati.user.domain.RefreshToken;
import com.bankati.user.domain.User;
import com.bankati.user.dto.LoginResponse;
import com.bankati.user.exception.AccountBlockedException;
import com.bankati.user.exception.InvalidRefreshTokenException;
import com.bankati.user.repository.RefreshTokenRepository;
import com.bankati.user.repository.UserRepository;

import com.nimbusds.jose.jwk.RSAKey;

/**
 * Émission des jetons d'une session : access token JWT RS256 (court, non révocable, vérifié sans appel réseau
 * par la gateway et les services) + refresh token opaque (long, révocable, à usage unique, vérifié ici seulement).
 *
 * Claims de l'access token : {@code iss}, {@code aud}, {@code sub} (id de l'utilisateur), {@code iat}, {@code exp},
 * {@code jti}, {@code roles} (liste, vide tant que le mot de passe provisoire n'est pas changé) et
 * {@code pwd_change_required} (présent seulement dans ce cas).
 */
@Service
@Transactional(readOnly = true)
public class TokenService {

    private static final Logger log = LoggerFactory.getLogger(TokenService.class);

    public static final String ROLES_CLAIM = "roles";
    public static final String PASSWORD_CHANGE_CLAIM = "pwd_change_required";
    private static final int REFRESH_TOKEN_BYTES = 32;

    private final JwtEncoder jwtEncoder;
    private final String keyId;
    private final JwtProperties properties;
    private final RefreshTokenRepository refreshTokenRepository;
    private final UserRepository userRepository;
    private final SecureRandom random = new SecureRandom();

    public TokenService(JwtEncoder jwtEncoder, RSAKey jwtSigningKey, JwtProperties properties,
                        RefreshTokenRepository refreshTokenRepository, UserRepository userRepository) {
        this.jwtEncoder = jwtEncoder;
        this.keyId = jwtSigningKey.getKeyID();
        this.properties = properties;
        this.refreshTokenRepository = refreshTokenRepository;
        this.userRepository = userRepository;
    }

    /** Nouvelle session après une connexion réussie. */
    @Transactional
    public LoginResponse openSession(User user) {
        return newSession(user, Instant.now());
    }

    /**
     * Échange un refresh token contre une nouvelle paire (rotation). Le jeton présenté est consommé.
     *
     * noRollbackFor : la révocation de toutes les sessions (réutilisation détectée, compte bloqué) doit être
     * commitée alors que la méthode se termine par une exception.
     */
    @Transactional(noRollbackFor = {InvalidRefreshTokenException.class, AccountBlockedException.class})
    public LoginResponse refresh(String rawRefreshToken) {
        Instant now = Instant.now();
        RefreshToken token = refreshTokenRepository.findByTokenHash(hash(rawRefreshToken))
                .orElseThrow(InvalidRefreshTokenException::new);

        if (refreshTokenRepository.revokeIfActive(token.getId(), now) == 0) {
            if (!token.isExpired(now)) {
                // Jeton valide mais déjà consommé : il a été copié (vol) ou rejoué. On coupe toutes les sessions.
                refreshTokenRepository.revokeAllForUser(token.getUserId(), now);
                log.warn("Refresh token déjà consommé présenté à nouveau : toutes les sessions révoquées id={}",
                        token.getUserId());
            }
            throw new InvalidRefreshTokenException();
        }

        User user = userRepository.findById(token.getUserId()).orElseThrow(InvalidRefreshTokenException::new);
        if (user.isBlocked()) {
            refreshTokenRepository.revokeAllForUser(user.getId(), now);
            throw new AccountBlockedException();
        }
        return newSession(user, now);
    }

    /** Déconnexion : révoque le refresh token présenté (sans erreur s'il est inconnu ou déjà révoqué). */
    @Transactional
    public void revoke(String rawRefreshToken) {
        refreshTokenRepository.findByTokenHash(hash(rawRefreshToken))
                .ifPresent(token -> refreshTokenRepository.revokeIfActive(token.getId(), Instant.now()));
    }

    private LoginResponse newSession(User user, Instant now) {
        Instant accessExpiresAt = now.plus(properties.accessTokenTtl());
        String accessToken = encodeAccessToken(user, now, accessExpiresAt);

        String rawRefreshToken = randomToken();
        refreshTokenRepository.save(RefreshToken.create(user.getId(), hash(rawRefreshToken), now,
                now.plus(properties.refreshTokenTtl())));

        return new LoginResponse(user.getId(), user.getRole(), user.isMustChangePassword(), accessToken,
                rawRefreshToken, "Bearer", properties.accessTokenTtl().toSeconds());
    }

    private String encodeAccessToken(User user, Instant now, Instant expiresAt) {
        boolean passwordChangeRequired = user.isMustChangePassword();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .audience(List.of(properties.audience()))
                .subject(user.getId().toString())
                .issuedAt(now)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                // Mot de passe provisoire : aucun rôle, donc aucun accès métier nulle part (gateway et services)
                .claim(ROLES_CLAIM, passwordChangeRequired ? List.of() : List.of(user.getRole().name()));
        if (passwordChangeRequired) {
            claims.claim(PASSWORD_CHANGE_CLAIM, true);
        }
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyId).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
    }

    private String randomToken() {
        byte[] bytes = new byte[REFRESH_TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** SHA-256 suffit (pas de BCrypt) : le jeton est un aléa de 256 bits, impossible à deviner par force brute. */
    static String hash(String rawToken) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
