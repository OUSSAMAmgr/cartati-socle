package com.bankati.user.security;

import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.bankati.user.domain.User;
import com.bankati.user.exception.AccountBlockedException;
import com.bankati.user.exception.PasswordChangeRequiredException;
import com.bankati.user.exception.UnauthenticatedException;
import com.bankati.user.repository.UserRepository;
import com.cartati.commons.security.CartatiPrincipal;

/**
 * Identifie l'utilisateur à l'origine d'une requête à partir du JWT validé par Spring Security (cartati-commons).
 *
 * L'ancien en-tête X-User-Id (déclaré par l'appelant lui-même, donc falsifiable) n'est plus lu nulle part.
 * user-service relit en plus l'utilisateur en base : un compte bloqué perd l'accès immédiatement ici, sans
 * attendre l'expiration de son access token.
 */
@Component
public class CurrentUserProvider {

    private final UserRepository userRepository;

    public CurrentUserProvider(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    /** Identifiant tiré du jeton (claim {@code sub}), sans vérification en base. */
    public UUID currentUserId() {
        return CartatiPrincipal.current()
                .flatMap(CartatiPrincipal::userId)
                .orElseThrow(UnauthenticatedException::new);
    }

    /**
     * Retrouve l'utilisateur et vérifie qu'il peut agir :
     * compte existant, non bloqué, et mot de passe provisoire déjà changé.
     */
    @Transactional(readOnly = true)
    public AuthenticatedUser resolve() {
        User user = userRepository.findById(currentUserId()).orElseThrow(UnauthenticatedException::new);
        if (user.isBlocked()) {
            throw new AccountBlockedException();
        }
        if (user.isMustChangePassword()) {
            throw new PasswordChangeRequiredException();
        }
        return new AuthenticatedUser(user.getId(), user.getRole());
    }
}
