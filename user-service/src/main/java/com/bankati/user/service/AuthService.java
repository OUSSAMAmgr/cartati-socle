package com.bankati.user.service;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.bankati.user.domain.User;
import com.bankati.user.dto.ChangePasswordRequest;
import com.bankati.user.dto.LoginRequest;
import com.bankati.user.dto.LoginResponse;
import com.bankati.user.exception.AccountBlockedException;
import com.bankati.user.exception.InvalidCredentialsException;
import com.bankati.user.exception.InvalidPasswordChangeException;
import com.bankati.user.repository.UserRepository;
import com.bankati.user.token.TokenService;

/**
 * Vérification des identifiants et changement de mot de passe.
 *
 * Une connexion réussie ouvre une session : access token JWT RS256 + refresh token (TokenService).
 *
 * Blocage après {@value #MAX_FAILED_ATTEMPTS} échecs consécutifs. Piège évité : la classe est en
 * readOnly et une RuntimeException annule la transaction, donc l'incrément du compteur. login() a sa
 * propre transaction en écriture avec noRollbackFor pour que le compteur survive à l'exception.
 */
@Service
@Transactional(readOnly = true)
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    static final int MAX_FAILED_ATTEMPTS = 5;

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;

    public AuthService(UserRepository userRepository, PasswordEncoder passwordEncoder, TokenService tokenService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
    }

    @Transactional(noRollbackFor = {InvalidCredentialsException.class, AccountBlockedException.class})
    public LoginResponse login(LoginRequest request) {
        // Même erreur que le login soit inconnu ou le mot de passe faux :
        // on ne révèle pas quels numéros existent.
        User user = userRepository.findByPhoneNumber(request.phoneNumber())
                .orElseThrow(InvalidCredentialsException::new);

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            userRepository.incrementFailedAttempts(user.getId());
            if (userRepository.blockIfTooManyFailedAttempts(user.getId(), MAX_FAILED_ATTEMPTS) == 1) {
                log.warn("Compte bloqué après {} échecs de connexion id={}", MAX_FAILED_ATTEMPTS, user.getId());
                throw new AccountBlockedException();
            }
            log.info("Échec de connexion pour l'utilisateur id={}", user.getId());
            throw new InvalidCredentialsException();
        }
        if (user.isBlocked()) {
            throw new AccountBlockedException();
        }
        if (user.getFailedLoginAttempts() > 0) {
            userRepository.resetFailedAttempts(user.getId());
        }

        log.info("Connexion réussie id={} role={}", user.getId(), user.getRole());
        return tokenService.openSession(user);
    }

    @Transactional
    public void changePassword(UUID userId, ChangePasswordRequest request) {
        User user = userRepository.findById(userId).orElseThrow(InvalidCredentialsException::new);

        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }
        if (request.currentPassword().equals(request.newPassword())) {
            throw new InvalidPasswordChangeException("Le nouveau mot de passe doit être différent de l'actuel");
        }

        user.changePassword(passwordEncoder.encode(request.newPassword()));
        log.info("Mot de passe changé id={}", userId);
    }
}
