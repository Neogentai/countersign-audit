package dev.countersign.audit;

import static dev.countersign.audit.TestSupport.DAY_FROM;
import static dev.countersign.audit.TestSupport.DAY_TO;
import static dev.countersign.audit.TestSupport.access;
import static dev.countersign.audit.TestSupport.accessEvent;
import static dev.countersign.audit.TestSupport.newTenant;
import static dev.countersign.audit.TestSupport.post;
import static dev.countersign.audit.TestSupport.reader;
import static dev.countersign.audit.TestSupport.with;
import static dev.countersign.audit.TestSupport.writer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.quarkus.test.junit.QuarkusTest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;

/** Races are decided by the primary key, not by Java: these tests fire requests through a start gate. */
@QuarkusTest
class ConcurrencyTest {

    private static final int RACERS = 24;

    @Test
    void concurrentIdenticalReplaysCountOnce() throws Exception {
        String tenant = newTenant();
        String token = writer(tenant);
        List<Integer> statuses = race(i -> post(token, accessEvent("evt-race")).extract().statusCode());

        assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == 200).hasSize(RACERS - 1);
        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO)
                .body("eventCount", equalTo(1)).body("totalRecordCount", equalTo(25));
    }

    @Test
    void concurrentConflictingWritesHaveExactlyOneWinner() throws Exception {
        String tenant = newTenant();
        String token = writer(tenant);
        List<Integer> statuses = race(i ->
                post(token, with(accessEvent("evt-clash"), "recordCount", 1000 + i)).extract().statusCode());

        assertThat(statuses).filteredOn(s -> s == 201).hasSize(1);
        assertThat(statuses).filteredOn(s -> s == 409).hasSize(RACERS - 1);
        int total = access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO).body("eventCount", equalTo(1))
                .extract().path("totalRecordCount");
        assertThat(total).isBetween(1000, 1000 + RACERS - 1);
    }

    @Test
    void concurrentDistinctEventsAllCount() throws Exception {
        String tenant = newTenant();
        String token = writer(tenant);
        List<Integer> statuses = race(i -> post(token, accessEvent("evt-" + i)).extract().statusCode());

        assertThat(statuses).containsOnly(201);
        access(reader(tenant), "dataset-a", DAY_FROM, DAY_TO)
                .body("eventCount", equalTo(RACERS)).body("totalRecordCount", equalTo(25 * RACERS));
    }

    /** Runs RACERS calls released together by a latch; returns their results in index order. */
    private static <T> List<T> race(IntFunction<T> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(RACERS);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < RACERS; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.apply(index);
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
