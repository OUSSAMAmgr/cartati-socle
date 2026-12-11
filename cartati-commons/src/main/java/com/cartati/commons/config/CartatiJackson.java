package com.cartati.commons.config;

import java.util.TimeZone;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

/**
 * Réglages Jackson communs, appliqués par {@link CartatiCommonsAutoConfiguration} au builder de Spring Boot
 * (donc aux contrôleurs, aux RestClient et à Kafka s'il utilise l'ObjectMapper de Spring).
 * <ul>
 *   <li>{@code ACCEPT_FLOAT_AS_INT} désactivé : {@code "amount": 12.5} vers un {@code long} est refusé (400),
 *       jamais tronqué en 12 ;</li>
 *   <li>{@code ALLOW_COERCION_OF_SCALARS} désactivé : {@code "amount": "1250"} est refusé aussi ;</li>
 *   <li>{@code FAIL_ON_NULL_FOR_PRIMITIVES} : {@code null} vers un {@code long} n'est pas lu comme 0 ;</li>
 *   <li>dates ISO 8601 en UTC ({@code 2026-12-11T10:15:30Z}), jamais en timestamp numérique ;</li>
 *   <li>propriétés inconnues tolérées (lecteur tolérant : un champ ajouté au contrat ne casse personne).</li>
 * </ul>
 */
public final class CartatiJackson {

    private CartatiJackson() {
    }

    public static void configure(Jackson2ObjectMapperBuilder builder) {
        builder.modulesToInstall(new JavaTimeModule())
                .timeZone(TimeZone.getTimeZone("UTC"))
                .featuresToDisable(
                        DeserializationFeature.ACCEPT_FLOAT_AS_INT,
                        DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                        MapperFeature.ALLOW_COERCION_OF_SCALARS,
                        SerializationFeature.WRITE_DATES_AS_TIMESTAMPS,
                        SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS)
                .featuresToEnable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
    }
}
