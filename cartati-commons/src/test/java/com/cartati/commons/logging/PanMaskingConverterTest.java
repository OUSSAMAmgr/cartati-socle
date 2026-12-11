package com.cartati.commons.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.OutputStreamAppender;
import ch.qos.logback.core.encoder.LayoutWrappingEncoder;

/**
 * Preuve que les logs ne contiennent ni PAN ni CVV ni OTP : on écrit de vraies lignes de log
 * à travers le convertisseur %mask et on inspecte la sortie, pile d'exception comprise.
 */
class PanMaskingConverterTest {

    private static final String PAN = "4111111111111111";

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private Logger logger;
    private OutputStreamAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        PatternLayout layout = new PatternLayout();
        layout.setContext(context);
        layout.getInstanceConverterMap().put("mask", PanMaskingConverter.class.getName());
        // Même structure que cartati-logback.xml : %nopex puis %mask(... %ex)
        layout.setPattern("%nopex%mask(%-5level tx=%X{transactionId:-} %msg%n%ex)");
        layout.start();

        LayoutWrappingEncoder<ILoggingEvent> encoder = new LayoutWrappingEncoder<>();
        encoder.setContext(context);
        encoder.setLayout(layout);
        encoder.start();

        appender = new OutputStreamAppender<>();
        appender.setContext(context);
        appender.setEncoder(encoder);
        appender.setOutputStream(output);
        appender.start();

        logger = context.getLogger("test.masking");
        logger.setAdditive(false);
        logger.addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        logger.detachAppender(appender);
        appender.stop();
        MDC.clear();
    }

    private String logged() {
        return output.toString(StandardCharsets.UTF_8);
    }

    @Test
    void message_with_pan_and_cvv_is_masked() {
        logger.info("Autorisation pan={} cvv={} otp={} montant={}", PAN, "123", "654321", 1250);

        assertThat(logged())
                .doesNotContain(PAN)
                .doesNotContain("cvv=123")
                .doesNotContain("654321")
                .contains("pan=411111******1111")
                .contains("cvv=***")
                .contains("montant=1250")
                .doesNotContain("nopex");
    }

    @Test
    void exception_stack_trace_is_masked_too() {
        logger.error("Échec", new IllegalStateException("carte " + PAN + " refusée"));

        assertThat(logged())
                .contains("IllegalStateException")
                .contains("411111******1111")
                .doesNotContain(PAN);
    }

    @Test
    void transaction_id_from_mdc_is_printed() {
        MDC.put("transactionId", "3f2a9c1e-7b4d-4e8a-9c21-5d6e7f809a1b");
        logger.info("ok");
        assertThat(logged()).contains("tx=3f2a9c1e-7b4d-4e8a-9c21-5d6e7f809a1b");
    }
}
