package com.cartati.commons.logging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SensitiveDataMaskerTest {

    @ParameterizedTest
    @ValueSource(ints = {13, 14, 15, 16, 17, 18, 19})
    void any_sequence_of_13_to_19_digits_is_masked(int length) {
        String pan = "4" + "1".repeat(length - 1);
        String masked = SensitiveDataMasker.mask("pan=" + pan + " fin");
        assertThat(masked).doesNotContain(pan).contains("411111").contains("*").endsWith("1111 fin");
    }

    @Test
    void shorter_or_longer_digit_sequences_are_left_alone() {
        assertThat(SensitiveDataMasker.mask("montant 125000000000 centimes")).contains("125000000000");
        assertThat(SensitiveDataMasker.mask("ref 12345678901234567890")).contains("12345678901234567890");
    }

    @Test
    void grouped_pan_with_spaces_or_dashes_is_masked() {
        assertThat(SensitiveDataMasker.mask("carte 4111 1111 1111 1111 ok")).isEqualTo("carte 411111******1111 ok");
        assertThat(SensitiveDataMasker.mask("carte 4111-1111-1111-1111")).isEqualTo("carte 411111******1111");
    }

    @Test
    void pan_inside_json_is_masked() {
        assertThat(SensitiveDataMasker.mask("{\"pan\":\"5555555555554444\",\"amount\":1250}"))
                .isEqualTo("{\"pan\":\"555555******4444\",\"amount\":1250}");
    }

    @Test
    void cvv_otp_pin_and_password_values_are_masked_in_json_and_key_value() {
        String json = "{\"cvv\":\"123\",\"otp\": \"654321\",\"pin\":1234,\"password\":\"S3cret!\"}";
        assertThat(SensitiveDataMasker.mask(json))
                .isEqualTo("{\"cvv\":\"***\",\"otp\": \"***\",\"pin\":***,\"password\":\"***\"}");
        assertThat(SensitiveDataMasker.mask("verify otp=654321 cvv2=999, CVC: 321"))
                .isEqualTo("verify otp=*** cvv2=***, CVC: ***");
    }

    @Test
    void words_merely_containing_a_secret_name_are_untouched() {
        String text = "{\"otpRequired\":true,\"pinned\":\"x\",\"code\":\"OTP_INVALIDE\"}";
        assertThat(SensitiveDataMasker.mask(text)).isEqualTo(text);
    }

    @Test
    void uuid_transaction_id_is_not_mistaken_for_a_pan() {
        String text = "tx=3f2a9c1e-7b4d-4e8a-9c21-5d6e7f809a1b";
        assertThat(SensitiveDataMasker.mask(text)).isEqualTo(text);
    }

    @Test
    void null_and_empty_are_returned_as_is() {
        assertThat(SensitiveDataMasker.mask(null)).isNull();
        assertThat(SensitiveDataMasker.mask("")).isEmpty();
    }
}
