package com.cartati.commons.logging;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.cartati.commons.card.PanMasker;

/**
 * Masque les données sensibles dans un texte libre (ligne de log, message d'exception) :
 * <ul>
 *   <li>toute suite de 13 à 19 chiffres, collés ou groupés par 4 avec espaces/tirets → PAN masqué
 *       ({@code 411111******1111}) ;</li>
 *   <li>la valeur des champs {@code cvv}, {@code cvv2}, {@code cvc}, {@code otp}, {@code pin},
 *       {@code password} (formats JSON {@code "cvv":"123"} et clé=valeur {@code cvv=123}) → {@code ***}.</li>
 * </ul>
 * On préfère masquer trop (un horodatage en millisecondes de 13 chiffres sera masqué) que pas assez.
 */
public final class SensitiveDataMasker {

    /** 13 à 19 chiffres collés, ou 4 groupes de 4 (et un reste de 1 à 3) séparés par espace/tiret. */
    private static final Pattern PAN = Pattern.compile(
            "(?<!\\d)(?:\\d{13,19}|\\d{4}(?:[ -]\\d{4}){2,3}(?:[ -]?\\d{1,3})?)(?!\\d)");

    /** Nom du champ sensible, séparateur (":" JSON ou "=" clé-valeur), valeur. */
    private static final Pattern SECRET_FIELD = Pattern.compile(
            "(?i)(\"?\\b(?:cvv2?|cvc|otp|pin|password)\\b\"?\\s*[:=]\\s*\"?)([^\"\\s,;&}\\]]+)");

    private SensitiveDataMasker() {
    }

    public static String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = maskSecretFields(text);
        return maskPans(result);
    }

    private static String maskSecretFields(String text) {
        return SECRET_FIELD.matcher(text).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + "***"));
    }

    private static String maskPans(String text) {
        Matcher m = PAN.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length());
        do {
            String digits = PanMasker.normalize(m.group());
            String masked = PanMasker.isPlausiblePan(digits) ? PanMasker.mask(digits) : "*".repeat(digits.length());
            m.appendReplacement(sb, Matcher.quoteReplacement(masked));
        } while (m.find());
        m.appendTail(sb);
        return sb.toString();
    }
}
