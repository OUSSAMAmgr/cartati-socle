package com.bankati.user.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.bankati.user.domain.Role;
import com.bankati.user.domain.User;
import com.bankati.user.domain.UserStatus;
import com.bankati.user.dto.LoginRequest;
import com.bankati.user.exception.AccountBlockedException;
import com.bankati.user.exception.InvalidCredentialsException;
import com.bankati.user.repository.UserRepository;
import com.bankati.user.service.AuthService;

/**
 * Blocage après 5 échecs, testé avec la vraie transaction Spring : c'est ici que se voit le piège
 * « @Transactional + RuntimeException = rollback du compteur ».
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoginLockoutIntegrationTest {

    private static final String PASSWORD = "Bon-Mot-De-Passe-2026";
    private static final AtomicLong PHONE_SEQ = new AtomicLong(700_000_000L);

    @Autowired
    private MockMvc mvc;
    @Autowired
    private AuthService authService;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    void failed_attempt_counter_survives_the_invalid_credentials_exception() {
        User user = newUser();

        try {
            authService.login(new LoginRequest(user.getPhoneNumber(), "mauvais"));
        } catch (InvalidCredentialsException expected) {
            // l'exception traverse le proxy transactionnel...
        }

        // ... et pourtant l'incrément est commité grâce à noRollbackFor
        assertThat(reload(user).getFailedLoginAttempts()).isEqualTo(1);
    }

    @Test
    void five_failed_logins_block_the_account() throws Exception {
        User user = newUser();

        for (int i = 1; i <= 4; i++) {
            login(user.getPhoneNumber(), "mauvais")
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        }
        login(user.getPhoneNumber(), "mauvais")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_BLOCKED"));

        // Même le bon mot de passe est refusé ensuite
        login(user.getPhoneNumber(), PASSWORD)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_BLOCKED"));

        User reloaded = reload(user);
        assertThat(reloaded.getStatus()).isEqualTo(UserStatus.BLOCKED);
        assertThat(reloaded.getFailedLoginAttempts()).isEqualTo(5);
    }

    @Test
    void successful_login_resets_the_counter() throws Exception {
        User user = newUser();
        for (int i = 0; i < 4; i++) {
            login(user.getPhoneNumber(), "mauvais").andExpect(status().isUnauthorized());
        }

        login(user.getPhoneNumber(), PASSWORD).andExpect(status().isOk());
        assertThat(reload(user).getFailedLoginAttempts()).isZero();

        // Le compteur repart de zéro : 4 nouveaux échecs ne bloquent pas
        for (int i = 0; i < 4; i++) {
            login(user.getPhoneNumber(), "mauvais").andExpect(status().isUnauthorized());
        }
        assertThat(reload(user).getStatus()).isEqualTo(UserStatus.ACTIVE);
    }

    @Test
    void unknown_phone_and_wrong_password_give_the_same_error() throws Exception {
        User user = newUser();

        login(nextPhone(), "mauvais")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.detail").value("Identifiants incorrects"));
        login(user.getPhoneNumber(), "mauvais")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.detail").value("Identifiants incorrects"));
    }

    @Test
    void ten_concurrent_failed_logins_are_all_counted() throws Exception {
        User user = newUser();
        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Class<?>>> results = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    try {
                        authService.login(new LoginRequest(user.getPhoneNumber(), "mauvais"));
                        return null;
                    } catch (RuntimeException e) {
                        return e.getClass();
                    }
                }));
            }
            start.countDown();

            List<Class<?>> outcomes = new ArrayList<>();
            for (Future<Class<?>> result : results) {
                outcomes.add(result.get(30, TimeUnit.SECONDS));
            }

            User reloaded = reload(user);
            assertThat(reloaded.getFailedLoginAttempts()).isEqualTo(threads);
            assertThat(reloaded.getStatus()).isEqualTo(UserStatus.BLOCKED);
            // Une seule tentative franchit le seuil
            assertThat(outcomes).filteredOn(c -> c == AccountBlockedException.class).hasSize(1);
            assertThat(outcomes).filteredOn(c -> c == InvalidCredentialsException.class).hasSize(threads - 1);
        } finally {
            pool.shutdownNow();
        }
    }

    private User newUser() {
        String phone = nextPhone();
        User user = User.create(phone, "Test", "Blocage", null, "CIN" + phone, Role.CLIENT,
                passwordEncoder.encode(PASSWORD), null);
        return userRepository.save(user);
    }

    private User reload(User user) {
        return userRepository.findById(user.getId()).orElseThrow();
    }

    private static String nextPhone() {
        return "0" + PHONE_SEQ.incrementAndGet();
    }

    private ResultActions login(String phone, String password) throws Exception {
        return mvc.perform(post("/api/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"phoneNumber": "%s", "password": "%s"}
                        """.formatted(phone, password)));
    }
}
