package com.bankati.user.domain;

/**
 * Profils de la plateforme.
 * <ul>
 *   <li>ADMIN : administre la plateforme, crée les agents, commerçants et testeurs de résilience.</li>
 *   <li>AGENT : travaille en agence, crée les clients.</li>
 *   <li>CLIENT : porteur de carte, accède à son espace (app porteur).</li>
 *   <li>MERCHANT : commerçant, encaisse des paiements (acquéreur, équipe A).</li>
 *   <li>RESILIENCE_TESTER : testeur de résilience, seul rôle autorisé à injecter le mode panne dans le switch.</li>
 * </ul>
 * Le rôle est publié dans le claim {@code roles} des JWT (Spring Security : ROLE_&lt;rôle&gt;).
 */
public enum Role {
    ADMIN,
    AGENT,
    CLIENT,
    MERCHANT,
    RESILIENCE_TESTER
}
