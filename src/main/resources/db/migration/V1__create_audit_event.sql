-- Append-only audit event log. Counts are SUMs over this table, never stored counters:
-- accepting, deduplicating and "changing a count" is therefore one INSERT, atomic by construction,
-- and there is no hot counter row for concurrent writers to contend on.
create table audit_event (
    tenant_id     text        not null,                       -- from the verified JWT only
    reporter_sub  text        not null,                       -- verified JWT `sub` of the reporting service
    event_id      text        not null,                       -- producer-chosen idempotency key
    kind          text        not null,
    service_name  text        not null,
    user_id       text        not null,
    dataset_id    text        not null,
    provider_id   text,
    occurred_at   timestamptz not null,                       -- occurrence time: what queries filter on
    record_count  bigint      not null,
    received_at   timestamptz not null default now(),         -- receipt time: diagnostics only

    -- The deduplication key from the spec. A concurrent duplicate INSERT waits on this index entry
    -- and then takes the ON CONFLICT path, so concurrent replays count exactly once.
    constraint audit_event_pk primary key (tenant_id, reporter_sub, event_id),
    constraint audit_event_kind_chk check (kind in ('INGEST', 'ACCESS')),
    constraint audit_event_record_count_chk check (record_count >= 0),
    constraint audit_event_provider_chk check (kind <> 'INGEST' or provider_id is not null)
);

-- GET /v1/audit/access: equality on tenant + dataset, range on occurred_at, ordered by
-- (occurred_at, reporter_sub, event_id). The tiebreaker is tenant-scoped on purpose: a global sequence in a
-- pagination cursor would let one tenant estimate every tenant's write volume.
-- Partial (ACCESS rows only) and covering, so the page and its total are index-only scans once vacuumed.
create index audit_event_access_idx
    on audit_event (tenant_id, dataset_id, occurred_at, reporter_sub, event_id)
    include (user_id, service_name, record_count)
    where kind = 'ACCESS';

-- GET /v1/audit/ingest-counts: equality on tenant, range on occurred_at, optional filters applied to
-- the included columns, grouped by dataset/provider.
create index audit_event_ingest_idx
    on audit_event (tenant_id, occurred_at)
    include (dataset_id, provider_id, user_id, service_name, record_count)
    where kind = 'INGEST';
