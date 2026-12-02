package com.incidentanalyzer.auth;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

/** Static accessors for the authenticated principal carried in the JWT. */
public final class CurrentUser {

    private CurrentUser() {}

    public static UUID id() {
        Jwt jwt = jwt();
        return jwt == null ? null : UUID.fromString(jwt.getSubject());
    }

    public static String email() {
        Jwt jwt = jwt();
        if (jwt != null) return jwt.getClaimAsString("email");
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth == null ? null : auth.getName();
    }

    public static String displayName() {
        Jwt jwt = jwt();
        return jwt == null ? "system" : jwt.getClaimAsString("name");
    }

    private static Jwt jwt() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof Jwt jwt ? jwt : null;
    }
}
