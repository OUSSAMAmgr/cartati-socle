package com.cartati.commons.transaction;

/**
 * Codes de refus communs aux 3 équipes (même liste dans les contrats OpenAPI).
 * Ajouter un code = l'ajouter ici ET dans les contrats (enum RefusalCode), même ticket CFL.
 */
public enum RefusalCode {

    SOLDE_INSUFFISANT("Solde ou provision insuffisant"),
    CARTE_BLOQUEE("Carte bloquée ou en opposition"),
    CARTE_EXPIREE("Carte expirée"),
    PLAFOND_DEPASSE("Plafond dépassé"),
    OTP_INVALIDE("Code OTP invalide ou expiré"),
    FRAUDE_SUSPECTEE("Suspicion de fraude"),
    BANQUE_INDISPONIBLE("Banque émettrice indisponible");

    private final String label;

    RefusalCode(String label) {
        this.label = label;
    }

    /** Libellé français affichable. */
    public String label() {
        return label;
    }
}
