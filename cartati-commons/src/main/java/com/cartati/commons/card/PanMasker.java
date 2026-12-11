package com.cartati.commons.card;

/**
 * Masquage du numéro de carte (PAN) : 6 premiers chiffres (BIN) + 4 derniers, ex. {@code 411111******1111}.
 * Le PAN complet n'existe en clair que chez l'émetteur (chiffré AES-GCM au repos) : partout ailleurs
 * on ne manipule que la forme masquée.
 */
public final class PanMasker {

    public static final int MIN_LENGTH = 13;
    public static final int MAX_LENGTH = 19;
    private static final int VISIBLE_START = 6;
    private static final int VISIBLE_END = 4;

    private PanMasker() {
    }

    /**
     * Masque un PAN. Les espaces et tirets sont ignorés. Une valeur qui n'est pas un PAN plausible
     * (pas 13 à 19 chiffres) est entièrement masquée : on ne renvoie jamais une donnée douteuse en clair.
     */
    public static String mask(String pan) {
        if (pan == null) {
            return null;
        }
        String digits = normalize(pan);
        if (!isPlausiblePan(digits)) {
            return "*".repeat(Math.max(4, digits.length()));
        }
        int hidden = digits.length() - VISIBLE_START - VISIBLE_END;
        return digits.substring(0, VISIBLE_START) + "*".repeat(hidden) + digits.substring(digits.length() - VISIBLE_END);
    }

    /** Les 4 derniers chiffres (affichage « •••• 1111 »). */
    public static String lastFour(String pan) {
        String digits = requirePan(pan);
        return digits.substring(digits.length() - VISIBLE_END);
    }

    /** Le BIN (6 premiers chiffres), utilisé par le switch pour le routage. */
    public static String bin(String pan) {
        return requirePan(pan).substring(0, VISIBLE_START);
    }

    /** Retire espaces et tirets. */
    public static String normalize(String pan) {
        return pan.replace(" ", "").replace("-", "");
    }

    public static boolean isPlausiblePan(String digits) {
        if (digits.length() < MIN_LENGTH || digits.length() > MAX_LENGTH) {
            return false;
        }
        return digits.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    private static String requirePan(String pan) {
        if (pan == null || !isPlausiblePan(normalize(pan))) {
            throw new IllegalArgumentException("PAN invalide");
        }
        return normalize(pan);
    }
}
