package com.cartati.commons.money;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

class MoneyTest {

    @Test
    void cents_round_trip_is_exact() {
        assertThat(Money.ofCents(1250).toCents()).isEqualTo(1250);
        assertThat(Money.ofCents(1250).amount()).isEqualByComparingTo("12.50");
        assertThat(Money.ofCents(1).toString()).isEqualTo("0.01");
        assertThat(Money.ofCents(-300).toCents()).isEqualTo(-300);
    }

    @Test
    void decimal_with_two_digits_is_accepted() {
        assertThat(Money.of(new BigDecimal("12.5")).toCents()).isEqualTo(1250);
        assertThat(Money.parse(" 12.50 ").toCents()).isEqualTo(1250);
        assertThat(Money.parse("12").toCents()).isEqualTo(1200);
    }

    @Test
    void trailing_zeros_beyond_cent_are_not_a_problem() {
        assertThat(Money.parse("12.5000").toCents()).isEqualTo(1250);
    }

    @Test
    void precision_finer_than_cent_is_refused_never_rounded() {
        assertThatThrownBy(() -> Money.parse("12.345"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("centime");
        assertThatThrownBy(() -> Money.of(new BigDecimal("0.001"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unreadable_text_is_refused() {
        assertThatThrownBy(() -> Money.parse("douze")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void arithmetic_and_comparisons_use_values() {
        Money a = Money.ofCents(1000);
        Money b = Money.ofCents(250);
        assertThat(a.plus(b)).isEqualTo(Money.ofCents(1250));
        assertThat(b.minus(a)).isEqualTo(Money.ofCents(-750));
        assertThat(b.minus(a).isNegative()).isTrue();
        assertThat(a.isGreaterThan(b)).isTrue();
        assertThat(b.isLessThan(a)).isTrue();
        assertThat(a.isGreaterThanOrEqualTo(Money.ofCents(1000))).isTrue();
        assertThat(Money.ZERO.isZero()).isTrue();
        assertThat(a.isPositive()).isTrue();
    }

    @Test
    void equal_amounts_with_different_input_scale_are_equal() {
        Money a = Money.of(new BigDecimal("12.5"));
        Money b = Money.ofCents(1250);
        assertThat(a).isEqualTo(b).hasSameHashCodeAs(b);
    }

    @Test
    void to_cents_overflow_is_detected() {
        Money huge = Money.ofCents(Long.MAX_VALUE).plus(Money.ofCents(1));
        assertThatThrownBy(huge::toCents).isInstanceOf(ArithmeticException.class);
    }
}
