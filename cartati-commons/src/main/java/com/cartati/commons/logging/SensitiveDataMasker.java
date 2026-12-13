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
 * Seule exception : un UUID ({@code transactionId}) ou un id de trace (32 hexadécimaux) n'est jamais touché, même si un morceau
 * ressemble à des groupes de 4 chiffres (sinon le paiement ne se retrouve plus dans les logs). Un UUID ne peut
 * pas contenir de PAN : ses groupes font au plus 12 caractères (un PAN fait 13 à 19 chiffres, jamais 32).
 */
public final class SensitiveDataMasker {

    /** 13 à 19 chiffres collés, ou 4 groupes de 4 (et un reste de 1 à 3) séparés par espace/tiret. */
    private static final Pattern PAN = Pattern.compile(
            "(?<!\\d)(?:\\d{13,19}|\\d{4}(?:[ -]\\d{4}){2,3}(?:[ -]?\\d{1,3})?)(?!\\d)");

    /** UUID 8-4-4-4-12 ou id de trace W3C (32 hexadécimaux), qui ne fait pas partie d'un mot plus long. */
    private static final Pattern UUID = Pattern.compile("(?<![0-9A-Za-z-])(?:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-"
            + "[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}|[0-9a-fA-F]{32})(?![0-9A-Za-z-])");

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

    /** Masque les PAN hors des UUID : chaque UUID est recopié tel quel, le texte entre deux UUID est masqué. */
    private static String maskPans(String text) {
        Matcher uuid = UUID.matcher(text);
        if (!uuid.find()) {
            return maskPansIn(text);
        }
        StringBuilder sb = new StringBuilder(text.length());
        int from = 0;
        do {
            sb.append(maskPansIn(text.substring(from, uuid.start()))).append(uuid.group());
            from = uuid.end();
        } while (uuid.find());
        return sb.append(maskPansIn(text.substring(from))).toString();
    }

    private static String maskPansIn(String text) {
        if (text.isEmpty()) {
            return text;
        }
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
