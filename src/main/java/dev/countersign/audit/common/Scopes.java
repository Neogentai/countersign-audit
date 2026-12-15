package dev.countersign.audit.common;

/** OAuth scopes, mapped to roles from the token's space-delimited `scope` claim. */
public final class Scopes {
    public static final String WRITE = "audit:write";
    public static final String READ = "audit:read";

    private Scopes() {}
}
