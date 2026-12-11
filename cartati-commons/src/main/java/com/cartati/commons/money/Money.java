package com.cartati.commons.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Montant monétaire (devise unique de l'écosystème : MAD).
 *
 * Règle CARTATI : {@code long} en centimes dans les messages (JSON, Kafka), {@code BigDecimal} dans le code,
 * {@code BIGINT} en base. Jamais de {@code double} ni de {@code float}.
 *
 * Le montant est toujours stocké avec exactement 2 décimales. Une valeur plus précise que le centime
 * (ex. 12.345) est refusée : on n'arrondit jamais un montant en silence.
 */
public final class Money implements Comparable<Money> {

    public static final int SCALE = 2;
    public static final Money ZERO = new Money(BigDecimal.ZERO.setScale(SCALE));

    private final BigDecimal amount;

    private Money(BigDecimal amount) {
        this.amount = amount;
    }

    /** Depuis un montant en centimes (format des messages). */
    public static Money ofCents(long cents) {
        return new Money(BigDecimal.valueOf(cents, SCALE));
    }

    /** Depuis un montant décimal (ex. 12.50). Refuse plus de 2 décimales significatives. */
    public static Money of(BigDecimal amount) {
        Objects.requireNonNull(amount, "amount");
        try {
            return new Money(amount.setScale(SCALE, RoundingMode.UNNECESSARY));
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("Montant plus précis que le centime : " + amount.toPlainString(), e);
        }
    }

    /** Depuis une saisie texte (ex. "12.50"). Refuse plus de 2 décimales significatives. */
    public static Money parse(String amount) {
        Objects.requireNonNull(amount, "amount");
        try {
            return of(new BigDecimal(amount.trim()));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Montant illisible : " + amount, e);
        }
    }

    /** Montant en centimes pour les messages. Lève ArithmeticException en cas de dépassement de long. */
    public long toCents() {
        return amount.movePointRight(SCALE).longValueExact();
    }

    public BigDecimal amount() {
        return amount;
    }

    public Money plus(Money other) {
        return new Money(amount.add(other.amount));
    }

    public Money minus(Money other) {
        return new Money(amount.subtract(other.amount));
    }

    public boolean isZero() {
        return amount.signum() == 0;
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    public boolean isGreaterThan(Money other) {
        return compareTo(other) > 0;
    }

    public boolean isGreaterThanOrEqualTo(Money other) {
        return compareTo(other) >= 0;
    }

    public boolean isLessThan(Money other) {
        return compareTo(other) < 0;
    }

    @Override
    public int compareTo(Money other) {
        return amount.compareTo(other.amount);
    }

    /** Égalité de valeur : l'échelle est toujours 2, donc 12.5 et 12.50 sont le même montant. */
    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof Money other && amount.equals(other.amount));
    }

    @Override
    public int hashCode() {
        return amount.hashCode();
    }

    /** Ex. "12.50". */
    @Override
    public String toString() {
        return amount.toPlainString();
    }
}
