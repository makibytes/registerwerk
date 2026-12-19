package de.makibytes.registerwerk.connection.web;

import de.makibytes.registerwerk.customer.api.EntityType;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.shared.SecurityUtils;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Which side of a connection the caller may act for: an issuer's issuers and company admins ask, an investor's
 * investors and company admins answer. An operator impersonating the company sees what it sees; read-only sessions
 * cannot change anything whatever this says.
 */
@Component("connectionAccessChecker")
public class ConnectionAccessChecker {

    private final LegalEntityRepository entities;

    public ConnectionAccessChecker(LegalEntityRepository entities) {
        this.entities = entities;
    }

    public boolean canRequest(Authentication auth) {
        return actsFor(auth, EntityType.ISSUER, "ISSUER");
    }

    public boolean canAnswer(Authentication auth) {
        return actsFor(auth, EntityType.INVESTOR, "INVESTOR");
    }

    private boolean actsFor(Authentication auth, EntityType type, String role) {
        UUID entityId = SecurityUtils.extractEntityId(auth);
        if (entityId == null) {
            return false;
        }
        List<String> roles = SecurityUtils.extractRoles(auth);
        if (!SecurityUtils.isImpersonatingAdmin(auth) && !roles.contains(role) && !roles.contains("COMPANY_ADMIN")) {
            return false;
        }
        return entities.findById(entityId).map(e -> e.getType() == type).orElse(false);
    }
}
