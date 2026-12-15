package dev.countersign.audit.query;

import java.math.BigInteger;

/**
 * Ingestion total for one dataset/provider pair. {@code recordCount} is arbitrary precision because
 * Postgres sums bigint into numeric, and many large events could exceed a Java long.
 */
public record IngestGroup(String datasetId, String providerId, BigInteger recordCount, long eventCount) {}
