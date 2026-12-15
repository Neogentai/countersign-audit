package dev.countersign.audit.common;

/**
 * Who is calling, taken only from the verified JWT. {@code tenantId} scopes every read and write;
 * {@code subject} is the reporting service on POST and the auditor on GET.
 */
public record Caller(String tenantId, String subject) {}
