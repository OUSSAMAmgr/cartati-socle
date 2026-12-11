package com.bankati.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import com.bankati.user.domain.Role;
import com.bankati.user.domain.User;
import com.bankati.user.dto.LoginRequest;
import com.bankati.user.dto.LoginResponse;
import com.bankati.user.exception.AccountBlockedException;
import com.bankati.user.exception.InvalidCredentialsException;
import com.bankati.user.repository.UserRepository;
import com.bankati.user.token.TokenService;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    private static final String PHONE = "0611111111";

    @Mock
    private UserRepository userRepository;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private TokenService tokenService;

    private AuthService authService;
    private User user;
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        authService = new AuthService(userRepository, passwordEncoder, tokenService);
        user = User.create(PHONE, "Sara", "Alaoui", null, "AB123456", Role.CLIENT, "hash", null);
        ReflectionTestUtils.setField(user, "id", userId);
    }

    @Test
    void unknown_phone_number_gives_invalid_credentials_without_counting() {
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> authService.login(new LoginRequest(PHONE, "x")))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(userRepository, never()).incrementFailedAttempts(any());
    }

    @Test
    void wrong_password_increments_the_counter_atomically() {
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("mauvais", "hash")).thenReturn(false);
        when(userRepository.blockIfTooManyFailedAttempts(userId, 5)).thenReturn(0);

        assertThatThrownBy(() -> authService.login(new LoginRequest(PHONE, "mauvais")))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(userRepository).incrementFailedAttempts(userId);
    }

    @Test
    void the_failure_that_reaches_the_threshold_blocks_the_account() {
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("mauvais", "hash")).thenReturn(false);
        when(userRepository.blockIfTooManyFailedAttempts(userId, 5)).thenReturn(1);

        assertThatThrownBy(() -> authService.login(new LoginRequest(PHONE, "mauvais")))
                .isInstanceOf(AccountBlockedException.class);
    }

    @Test
    void successful_login_resets_the_counter() {
        ReflectionTestUtils.setField(user, "failedLoginAttempts", 3);
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("bon", "hash")).thenReturn(true);
        LoginResponse session = new LoginResponse(userId, Role.CLIENT, true, "jwt", "refresh", "Bearer", 900);
        when(tokenService.openSession(user)).thenReturn(session);

        LoginResponse response = authService.login(new LoginRequest(PHONE, "bon"));

        assertThat(response).isSameAs(session);
        verify(userRepository).resetFailedAttempts(userId);
    }

    @Test
    void blocked_account_is_refused_even_with_the_right_password() {
        user.block();
        when(userRepository.findByPhoneNumber(PHONE)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("bon", "hash")).thenReturn(true);

        assertThatThrownBy(() -> authService.login(new LoginRequest(PHONE, "bon")))
                .isInstanceOf(AccountBlockedException.class);
        verify(tokenService, never()).openSession(any());
    }

    @Test
    void login_is_a_write_transaction_that_does_not_roll_back_on_login_errors() throws Exception {
        Method login = AuthService.class.getMethod("login", LoginRequest.class);
        Transactional tx = login.getAnnotation(Transactional.class);

        assertThat(tx).isNotNull();
        assertThat(tx.readOnly()).isFalse();
        List<Class<? extends Throwable>> noRollback = Arrays.asList(tx.noRollbackFor());
        assertThat(noRollback).contains(InvalidCredentialsException.class, AccountBlockedException.class);
    }
}
