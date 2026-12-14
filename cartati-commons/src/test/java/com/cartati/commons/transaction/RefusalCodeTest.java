package com.cartati.commons.transaction;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class RefusalCodeTest {

    @Test
    void the_seven_common_codes_exist_with_a_label() {
        assertThat(RefusalCode.values()).extracting(Enum::name).containsExactly(
                "SOLDE_INSUFFISANT", "CARTE_BLOQUEE", "CARTE_EXPIREE", "PLAFOND_DEPASSE",
                "OTP_INVALIDE", "FRAUDE_SUSPECTEE", "BANQUE_INDISPONIBLE");
        assertThat(Arrays.stream(RefusalCode.values()).map(RefusalCode::label)).allSatisfy(l -> assertThat(l).isNotBlank());
    }
}
