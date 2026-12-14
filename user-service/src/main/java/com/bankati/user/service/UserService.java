package com.bankati.user.service;

import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.bankati.user.domain.Role;
import com.bankati.user.domain.User;
import com.bankati.user.dto.CreateUserRequest;
import com.bankati.user.dto.CreatedUserResponse;
import com.bankati.user.dto.UserResponse;
import com.bankati.user.exception.DuplicateUserException;
import com.bankati.user.exception.ForbiddenOperationException;
import com.bankati.user.exception.UserNotFoundException;
import com.bankati.user.mapper.UserMapper;
import com.bankati.user.repository.RefreshTokenRepository;
import com.bankati.user.repository.UserRepository;
import com.bankati.user.security.AuthenticatedUser;

/**
 * Gestion des utilisateurs.
 *
 * Règles de création :
 * <ul>
 *   <li>un ADMIN peut créer tous les profils (ADMIN, AGENT, CLIENT, MERCHANT, RESILIENCE_TESTER) ;</li>
 *   <li>un AGENT peut créer uniquement des CLIENT ;</li>
 *   <li>les autres profils ne peuvent créer personne (bloqué dans le contrôleur).</li>
 * </ul>
 */
@Service
@Transactional(readOnly = true)
public class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class);

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TemporaryPasswordGenerator passwordGenerator;
    private final UserMapper mapper;
    private final RefreshTokenRepository refreshTokenRepository;

    public UserService(UserRepository userRepository, PasswordEncoder passwordEncoder,
                       TemporaryPasswordGenerator passwordGenerator, UserMapper mapper,
                       RefreshTokenRepository refreshTokenRepository) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.passwordGenerator = passwordGenerator;
        this.mapper = mapper;
    }

    @Transactional
    public CreatedUserResponse createUser(CreateUserRequest request, AuthenticatedUser creator) {
        checkCreationAllowed(creator.role(), request.role());

        if (userRepository.existsByPhoneNumber(request.phoneNumber())) {
            throw new DuplicateUserException("numéro de téléphone");
        }
        if (userRepository.existsByNationalId(request.nationalId())) {
            throw new DuplicateUserException("numéro de CIN");
        }

        String temporaryPassword = passwordGenerator.generate();
        User user = User.create(
                request.phoneNumber(),
                request.firstName(),
                request.lastName(),
                request.email(),
                request.nationalId(),
                request.role(),
                passwordEncoder.encode(temporaryPassword),
                creator.id());
        userRepository.save(user);

        // Jamais de mot de passe ni de CIN dans les logs
        log.info("Utilisateur créé id={} role={} par={}", user.getId(), user.getRole(), creator.id());
        return new CreatedUserResponse(mapper.toResponse(user), temporaryPassword);
    }

    public Page<UserResponse> findAll(Pageable pageable) {
        return userRepository.findAll(pageable).map(mapper::toResponse);
    }

    public UserResponse findById(UUID id) {
        return mapper.toResponse(getUser(id));
    }

    @Transactional
    public UserResponse block(UUID id, AuthenticatedUser admin) {
        if (id.equals(admin.id())) {
            throw new ForbiddenOperationException("Un administrateur ne peut pas bloquer son propre compte");
        }
        User user = getUser(id);
        user.block();
        // Plus de nouvel access token : ses sessions s'arrêtent au plus tard à l'expiration du jeton en cours (15 min)
        refreshTokenRepository.revokeAllForUser(id, Instant.now());
        log.info("Utilisateur bloqué id={} par={}", id, admin.id());
        return mapper.toResponse(user);
    }

    User getUser(UUID id) {
        return userRepository.findById(id).orElseThrow(() -> new UserNotFoundException(id));
    }

    /**
     * Liste blanche : on énumère ce qui est permis plutôt que ce qui est interdit.
     * (Bug corrigé : l'ancienne version n'interdisait que AGENT → ADMIN, un agent pouvait donc créer un agent.)
     */
    private void checkCreationAllowed(Role creatorRole, Role requestedRole) {
        boolean allowed = switch (creatorRole) {
            case ADMIN -> true;
            case AGENT -> requestedRole == Role.CLIENT;
            case CLIENT, MERCHANT, RESILIENCE_TESTER -> false;
        };
        if (!allowed) {
            throw new ForbiddenOperationException(creatorRole == Role.AGENT
                    ? "Un agent ne peut créer que des clients"
                    : "Ce profil ne peut pas créer d'utilisateur");
        }
    }
}
