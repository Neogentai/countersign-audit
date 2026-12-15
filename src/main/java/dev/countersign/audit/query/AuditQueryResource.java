package dev.countersign.audit.query;

import dev.countersign.audit.common.CallerContext;
import dev.countersign.audit.common.Scopes;
import dev.countersign.audit.common.Validation;
import dev.countersign.audit.query.AuditQueryRepository.AccessFilter;
import dev.countersign.audit.query.AuditQueryRepository.AccessPage;
import dev.countersign.audit.query.AuditQueryRepository.IngestFilter;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.UriInfo;
import java.util.List;
import org.jboss.resteasy.reactive.RestQuery;

/**
 * Both queries are scoped to the caller's verified tenant and use occurrence-time windows [from, to).
 * Freshness: an event is visible to queries as soon as its POST has returned 2xx (one primary,
 * synchronous commit), so acceptance and query visibility do not differ in this implementation.
 */
@Path("/v1/audit")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed(Scopes.READ)
public class AuditQueryResource {

    public record AccessItem(String eventId, String userId, String serviceName, long recordCount,
                             String occurredAt) {}

    public record AccessReport(String datasetId, String from, String to, long totalRecordCount, long eventCount,
                               List<AccessItem> items, String nextCursor) {}

    public record IngestGroup(String datasetId, String providerId, long recordCount, long eventCount) {}

    public record IngestReport(String from, String to, long totalRecordCount, List<IngestGroup> groups) {}

    private final CallerContext callerContext;
    private final AuditQueryRepository repository;

    public AuditQueryResource(CallerContext callerContext, AuditQueryRepository repository) {
        this.callerContext = callerContext;
        this.repository = repository;
    }

    /** Who accessed a dataset, how many records, and when. Totals cover the whole window, not one page. */
    @GET
    @Path("/access")
    public AccessReport access(@RestQuery String datasetId, @RestQuery String from, @RestQuery String to,
                               @RestQuery String userId, @RestQuery String serviceName,
                               @RestQuery String limit, @RestQuery String cursor, UriInfo uriInfo) {
        String tenantId = callerContext.current().tenantId();
        var v = new Validation();
        QueryParams.rejectAmbiguous(v, uriInfo.getQueryParameters(), "datasetId", "from", "to", "userId",
                "serviceName", "limit", "cursor");
        var filter = new AccessFilter(tenantId,
                v.requiredText("datasetId", datasetId),
                QueryParams.window(v, from, to),
                v.optionalText("userId", userId),
                v.optionalText("serviceName", serviceName));
        int pageSize = QueryParams.limit(v, limit);
        QueryParams.Cursor after = QueryParams.cursor(v, cursor);
        v.throwIfInvalid("Invalid query");

        AccessPage page = repository.access(filter, after, pageSize);
        List<AccessItem> items = page.rows().stream()
                .map(r -> new AccessItem(r.eventId(), r.userId(), r.serviceName(), r.recordCount(),
                        r.occurredAt().toString()))
                .toList();
        String next = page.hasMore()
                ? new QueryParams.Cursor(page.rows().getLast().occurredAt(), page.rows().getLast().id()).encode()
                : null;
        return new AccessReport(filter.datasetId(), filter.window().from().toString(),
                filter.window().to().toString(), page.totalRecordCount(), page.eventCount(), items, next);
    }

    /** Ingestion totals grouped by dataset and provider. ACCESS events are excluded. */
    @GET
    @Path("/ingest-counts")
    public IngestReport ingestCounts(@RestQuery String from, @RestQuery String to, @RestQuery String datasetId,
                                     @RestQuery String providerId, @RestQuery String userId,
                                     @RestQuery String serviceName, UriInfo uriInfo) {
        String tenantId = callerContext.current().tenantId();
        var v = new Validation();
        QueryParams.rejectAmbiguous(v, uriInfo.getQueryParameters(), "from", "to", "datasetId", "providerId",
                "userId", "serviceName");
        var filter = new IngestFilter(tenantId,
                QueryParams.window(v, from, to),
                v.optionalText("datasetId", datasetId),
                v.optionalText("providerId", providerId),
                v.optionalText("userId", userId),
                v.optionalText("serviceName", serviceName));
        v.throwIfInvalid("Invalid query");

        List<IngestGroup> groups = repository.ingestTotals(filter).stream()
                .map(r -> new IngestGroup(r.datasetId(), r.providerId(), r.recordCount(), r.eventCount()))
                .toList();
        long total = groups.stream().mapToLong(IngestGroup::recordCount).sum();
        return new IngestReport(filter.window().from().toString(), filter.window().to().toString(), total, groups);
    }
}
