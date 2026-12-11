package com.cartati.commons.transaction;

import java.util.EnumSet;
import java.util.Set;

/**
 * Machine à états partagée des transactions (identique chez A, B et C).
 *
 * <pre>
 * EN_ATTENTE ──► AUTORISEE ──► CAPTUREE ──► REMBOURSEE
 *     │              │
 *     ├──► REFUSEE    └──► ANNULEE
 *     └──► ANNULEE
 * </pre>
 * <ul>
 *   <li>EN_ATTENTE : demande envoyée, pas de réponse définitive (timeout, réponse perdue). Jamais AUTORISEE par défaut.</li>
 *   <li>EN_ATTENTE → ANNULEE : reversal après timeout.</li>
 *   <li>AUTORISEE → ANNULEE : annulation par le commerçant avant capture (libère la provision).</li>
 *   <li>CAPTUREE → REMBOURSEE : remboursement total. Un remboursement partiel laisse la transaction CAPTUREE.</li>
 *   <li>REFUSEE, ANNULEE, REMBOURSEE : états finaux.</li>
 * </ul>
 */
public enum TransactionStatus {

    EN_ATTENTE,
    AUTORISEE,
    REFUSEE,
    ANNULEE,
    CAPTUREE,
    REMBOURSEE;

    public boolean canTransitionTo(TransactionStatus target) {
        return target != null && allowedTargets().contains(target);
    }

    /** Vérifie la transition et lève {@link IllegalTransitionException} (409) si elle est interdite. */
    public TransactionStatus transitionTo(TransactionStatus target) {
        if (!canTransitionTo(target)) {
            throw new IllegalTransitionException(this, target);
        }
        return target;
    }

    public Set<TransactionStatus> allowedTargets() {
        return switch (this) {
            case EN_ATTENTE -> EnumSet.of(AUTORISEE, REFUSEE, ANNULEE);
            case AUTORISEE -> EnumSet.of(CAPTUREE, ANNULEE);
            case CAPTUREE -> EnumSet.of(REMBOURSEE);
            case REFUSEE, ANNULEE, REMBOURSEE -> EnumSet.noneOf(TransactionStatus.class);
        };
    }

    public boolean isFinal() {
        return allowedTargets().isEmpty();
    }
}
