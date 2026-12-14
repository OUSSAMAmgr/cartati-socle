package com.cartati.commons.security;

import java.util.List;

/**
 * Rôles portés par le claim {@code roles} des JWT émis par user-service (Spring Security : {@code ROLE_<rôle>}).
 * SERVICE : jeton d'un service obtenu par client credentials (appels entre services).
 */
public final class CartatiRoles {

    public static final String ADMIN = "ADMIN";
    public static final String AGENT = "AGENT";
    public static final String CLIENT = "CLIENT";
    public static final String MERCHANT = "MERCHANT";
    public static final String RESILIENCE_TESTER = "RESILIENCE_TESTER";
    public static final String SERVICE = "SERVICE";

    /** Au moins un de ces rôles est exigé par défaut : un jeton sans rôle (mot de passe provisoire) n'ouvre rien. */
    public static final List<String> ALL = List.of(ADMIN, AGENT, CLIENT, MERCHANT, RESILIENCE_TESTER, SERVICE);

    private CartatiRoles() {
    }
}
