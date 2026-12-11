package com.cartati.commons.card;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class PanMaskerTest {

    @Test
    void keeps_bin_and_last_four_only() {
        assertThat(PanMasker.mask("4111111111111111")).isEqualTo("411111******1111");
        assertThat(PanMasker.mask("378282246310005")).isEqualTo("378282*****0005");
        assertThat(PanMasker.mask("4111111111111111111")).isEqualTo("411111*********1111");
    }

    @Test
    void ignores_spaces_and_dashes() {
        assertThat(PanMasker.mask("4111 1111 1111 1111")).isEqualTo("411111******1111");
        assertThat(PanMasker.mask("4111-1111-1111-1111")).isEqualTo("411111******1111");
    }

    @Test
    void implausible_value_is_fully_masked_never_returned_in_clear() {
        assertThat(PanMasker.mask("123")).isEqualTo("****");
        assertThat(PanMasker.mask("41111111111x1111")).doesNotContain("4111").matches("\\*+");
        assertThat(PanMasker.mask(null)).isNull();
    }

    @Test
    void bin_and_last_four() {
        assertThat(PanMasker.bin("4111111111111111")).isEqualTo("411111");
        assertThat(PanMasker.lastFour("4111111111111111")).isEqualTo("1111");
    }

    @Test
    void bin_of_invalid_pan_throws_without_echoing_it() {
        assertThatThrownBy(() -> PanMasker.bin("4111")).hasMessage("PAN invalide");
    }
}
