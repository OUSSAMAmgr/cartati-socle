package com.cartati.commons.transaction;

import static com.cartati.commons.transaction.TransactionStatus.ANNULEE;
import static com.cartati.commons.transaction.TransactionStatus.AUTORISEE;
import static com.cartati.commons.transaction.TransactionStatus.CAPTUREE;
import static com.cartati.commons.transaction.TransactionStatus.EN_ATTENTE;
import static com.cartati.commons.transaction.TransactionStatus.REFUSEE;
import static com.cartati.commons.transaction.TransactionStatus.REMBOURSEE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class TransactionStatusTest {

    /** La table complète des transitions autorisées : toute autre transition est interdite. */
    private static final Map<TransactionStatus, Set<TransactionStatus>> ALLOWED = Map.of(
            EN_ATTENTE, EnumSet.of(AUTORISEE, REFUSEE, ANNULEE),
            AUTORISEE, EnumSet.of(CAPTUREE, ANNULEE),
            CAPTUREE, EnumSet.of(REMBOURSEE),
            REFUSEE, EnumSet.noneOf(TransactionStatus.class),
            ANNULEE, EnumSet.noneOf(TransactionStatus.class),
            REMBOURSEE, EnumSet.noneOf(TransactionStatus.class));

    @Test
    void every_pair_of_statuses_matches_the_documented_table() {
        for (TransactionStatus from : TransactionStatus.values()) {
            for (TransactionStatus to : TransactionStatus.values()) {
                assertThat(from.canTransitionTo(to))
                        .as("%s -> %s", from, to)
                        .isEqualTo(ALLOWED.get(from).contains(to));
            }
        }
    }

    @Test
    void pending_is_never_authorized_by_itself_and_no_status_loops() {
        for (TransactionStatus s : TransactionStatus.values()) {
            assertThat(s.canTransitionTo(s)).as("%s -> %s", s, s).isFalse();
        }
    }

    @Test
    void final_statuses_are_refused_cancelled_and_refunded() {
        assertThat(EnumSet.allOf(TransactionStatus.class).stream().filter(TransactionStatus::isFinal))
                .containsExactlyInAnyOrder(REFUSEE, ANNULEE, REMBOURSEE);
    }

    @Test
    void null_target_is_refused() {
        assertThat(EN_ATTENTE.canTransitionTo(null)).isFalse();
    }

    @Test
    void transition_to_allowed_status_returns_target() {
        assertThat(AUTORISEE.transitionTo(CAPTUREE)).isEqualTo(CAPTUREE);
    }

    @Test
    void forbidden_transition_throws_conflict_with_stable_code() {
        assertThatThrownBy(() -> REFUSEE.transitionTo(AUTORISEE))
                .isInstanceOfSatisfying(IllegalTransitionException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("TRANSITION_INTERDITE");
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getFrom()).isEqualTo(REFUSEE);
                    assertThat(e.getTo()).isEqualTo(AUTORISEE);
                });
    }

    @Test
    void captured_transaction_cannot_be_cancelled_only_refunded() {
        assertThat(CAPTUREE.canTransitionTo(ANNULEE)).isFalse();
        assertThat(CAPTUREE.canTransitionTo(REMBOURSEE)).isTrue();
    }
}
