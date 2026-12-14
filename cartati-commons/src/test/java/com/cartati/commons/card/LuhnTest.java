package com.cartati.commons.card;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class LuhnTest {

    @ParameterizedTest
    @ValueSource(strings = {"4111111111111111", "5555555555554444", "378282246310005", "6011111111111117",
            "4012888888881881", "79927398713"})
    void known_valid_numbers_pass(String number) {
        assertThat(Luhn.isValid(number)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"4111111111111112", "5555555555554443", "79927398710", "1234567812345678"})
    void wrong_check_digit_fails(String number) {
        assertThat(Luhn.isValid(number)).isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"4111 1111 1111 1111", "41111111111a1111", "0"})
    void non_digit_or_too_short_input_fails(String number) {
        assertThat(Luhn.isValid(number)).isFalse();
    }

    @Test
    void check_digit_completes_a_valid_number() {
        assertThat(Luhn.checkDigit("411111111111111")).isEqualTo(1);
        assertThat(Luhn.checkDigit("7992739871")).isEqualTo(3);
        for (String prefix : new String[] {"400000123456789", "53999900000000", "6011000990139"}) {
            assertThat(Luhn.isValid(prefix + Luhn.checkDigit(prefix))).as(prefix).isTrue();
        }
    }

    @Test
    void check_digit_refuses_non_digit_prefix() {
        assertThatThrownBy(() -> Luhn.checkDigit("41x1")).isInstanceOf(IllegalArgumentException.class);
    }
}
