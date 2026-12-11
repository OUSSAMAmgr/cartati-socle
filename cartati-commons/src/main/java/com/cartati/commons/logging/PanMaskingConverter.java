package com.cartati.commons.logging;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.pattern.CompositeConverter;

/**
 * Convertisseur Logback {@code %mask(...)} : applique {@link SensitiveDataMasker} à tout ce qu'il entoure
 * (message, MDC, pile d'exception). Déclaré dans {@code com/cartati/commons/logging/cartati-logback.xml},
 * lui-même inclus par le {@code logback-spring.xml} fourni par commons : un service qui dépend de commons
 * masque ses logs sans rien configurer.
 */
public class PanMaskingConverter extends CompositeConverter<ILoggingEvent> {

    @Override
    protected String transform(ILoggingEvent event, String in) {
        return SensitiveDataMasker.mask(in);
    }
}
