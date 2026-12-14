package com.cartati.commons.card;

/** Algorithme de Luhn (clé de contrôle des numéros de carte). */
public final class Luhn {

    private Luhn() {
    }

    /** Vrai si {@code number} ne contient que des chiffres (au moins 2) et respecte Luhn. */
    public static boolean isValid(String number) {
        if (number == null || number.length() < 2 || !isDigits(number)) {
            return false;
        }
        return sum(number, false) % 10 == 0;
    }

    /** Chiffre de contrôle à ajouter à {@code partial} pour obtenir un numéro valide. */
    public static int checkDigit(String partial) {
        if (partial == null || partial.isEmpty() || !isDigits(partial)) {
            throw new IllegalArgumentException("Le préfixe doit contenir uniquement des chiffres");
        }
        return (10 - sum(partial, true) % 10) % 10;
    }

    /**
     * Somme de Luhn en partant de la droite. Si {@code doubleFirst}, le chiffre le plus à droite est doublé
     * (cas du calcul de la clé, qui sera ajoutée à droite).
     */
    private static int sum(String digits, boolean doubleFirst) {
        int sum = 0;
        boolean doubleIt = doubleFirst;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (doubleIt) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            doubleIt = !doubleIt;
        }
        return sum;
    }

    private static boolean isDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
