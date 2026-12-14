package com.bankati.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.bankati.user.domain.Role;
import com.bankati.user.domain.User;
import com.bankati.user.dto.CreateUserRequest;
import com.bankati.user.dto.CreatedUserResponse;
import com.bankati.user.exception.DuplicateUserException;
import com.bankati.user.exception.ForbiddenOperationException;
import com.bankati.user.mapper.UserMapper;
import com.bankati.user.repository.RefreshTokenRepository;
import com.bankati.user.repository.UserRepository;
import com.bankati.user.security.AuthenticatedUser;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private TemporaryPasswordGenerator passwordGenerator;
    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    private UserService userService;

    private final AuthenticatedUser admin = new AuthenticatedUser(UUID.randomUUID(), Role.ADMIN);
    private final AuthenticatedUser agent = new AuthenticatedUser(UUID.randomUUID(), Role.AGENT);

    @BeforeEach
    void setUp() {
        userService = new UserService(userRepository, passwordEncoder, passwordGenerator, new UserMapper(),
                refreshTokenRepository);
    }

    @Test
    void admin_can_create_an_agent_with_a_hashed_temporary_password() {
        when(passwordGenerator.generate()).thenReturn("Temp1234abcd");
        when(passwordEncoder.encode("Temp1234abcd")).thenReturn("hashed");

        CreatedUserResponse response = userService.createUser(request("0611111111", Role.AGENT), admin);

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(saved.capture());
        assertThat(saved.getValue().getPasswordHash()).isEqualTo("hashed");
        assertThat(saved.getValue().isMustChangePassword()).isTrue();
        assertThat(saved.getValue().getCreatedBy()).isEqualTo(admin.id());
        assertThat(response.temporaryPassword()).isEqualTo("Temp1234abcd");
        assertThat(response.user().role()).isEqualTo(Role.AGENT);
    }

    @Test
    void agent_can_create_a_client() {
        when(passwordGenerator.generate()).thenReturn("Temp1234abcd");
        when(passwordEncoder.encode(any())).thenReturn("hashed");

        CreatedUserResponse response = userService.createUser(request("0622222222", Role.CLIENT), agent);

        assertThat(response.user().role()).isEqualTo(Role.CLIENT);
    }

    @Test
    void agent_cannot_create_an_admin() {
        assertThatThrownBy(() -> userService.createUser(request("0633333333", Role.ADMIN), agent))
                .isInstanceOf(ForbiddenOperationException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    void agent_cannot_create_an_agent() {
        assertThatThrownBy(() -> userService.createUser(request("0633333334", Role.AGENT), agent))
                .isInstanceOf(ForbiddenOperationException.class)
                .hasMessageContaining("que des clients");
        verify(userRepository, never()).save(any());
    }

    @Test
    void client_cannot_create_anyone() {
        AuthenticatedUser client = new AuthenticatedUser(UUID.randomUUID(), Role.CLIENT);
        assertThatThrownBy(() -> userService.createUser(request("0633333335", Role.CLIENT), client))
                .isInstanceOf(ForbiddenOperationException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    void admin_can_create_a_merchant_and_a_resilience_tester() {
        when(passwordGenerator.generate()).thenReturn("Temp1234abcd");
        when(passwordEncoder.encode(any())).thenReturn("hashed");

        assertThat(userService.createUser(request("0611111112", Role.MERCHANT), admin).user().role())
                .isEqualTo(Role.MERCHANT);
        assertThat(userService.createUser(request("0611111113", Role.RESILIENCE_TESTER), admin).user().role())
                .isEqualTo(Role.RESILIENCE_TESTER);
    }

    @Test
    void agent_cannot_create_a_merchant_or_a_resilience_tester() {
        assertThatThrownBy(() -> userService.createUser(request("0633333336", Role.MERCHANT), agent))
                .isInstanceOf(ForbiddenOperationException.class);
        assertThatThrownBy(() -> userService.createUser(request("0633333337", Role.RESILIENCE_TESTER), agent))
                .isInstanceOf(ForbiddenOperationException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    void merchant_and_resilience_tester_cannot_create_anyone() {
        for (Role role : new Role[] {Role.MERCHANT, Role.RESILIENCE_TESTER}) {
            AuthenticatedUser caller = new AuthenticatedUser(UUID.randomUUID(), role);
            assertThatThrownBy(() -> userService.createUser(request("0633333338", Role.CLIENT), caller))
                    .isInstanceOf(ForbiddenOperationException.class);
        }
        verify(userRepository, never()).save(any());
    }

    @Test
    void creation_is_refused_when_phone_number_already_exists() {
        when(userRepository.existsByPhoneNumber("0644444444")).thenReturn(true);

        assertThatThrownBy(() -> userService.createUser(request("0644444444", Role.CLIENT), admin))
                .isInstanceOf(DuplicateUserException.class);
        verify(userRepository, never()).save(any());
    }

    @Test
    void admin_cannot_block_himself() {
        assertThatThrownBy(() -> userService.block(admin.id(), admin))
                .isInstanceOf(ForbiddenOperationException.class);
    }

    @Test
    void blocking_a_user_changes_its_status() {
        User user = User.create("0655555555", "Sara", "Alaoui", null, "AB123456", Role.CLIENT, "hash", admin.id());
        UUID id = UUID.randomUUID();
        when(userRepository.findById(id)).thenReturn(Optional.of(user));

        userService.block(id, admin);

        assertThat(user.isBlocked()).isTrue();
        verify(refreshTokenRepository).revokeAllForUser(eq(id), any());
    }

    private static CreateUserRequest request(String phone, Role role) {
        return new CreateUserRequest(phone, "Youssef", "Bennani", null, "CIN" + phone, role);
    }
}
