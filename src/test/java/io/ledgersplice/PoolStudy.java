package io.ledgersplice;

import com.zaxxer.hikari.*;
import java.sql.SQLTransientConnectionException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/** Induce connection contention without changing any application tables or running service. */
public final class PoolStudy {
    public static void main(String[] args) throws Exception {
        var rows = new ArrayList<Map<String,Object>>();
        try (var postgres = new PostgreSQLContainer("postgres:17-alpine")) {
            postgres.start();
            var config = new HikariConfig();
            config.setJdbcUrl(postgres.getJdbcUrl());
            config.setUsername(postgres.getUsername());
            config.setPassword(postgres.getPassword());
            config.setMaximumPoolSize(2);
            config.setMinimumIdle(2);
            config.setConnectionTimeout(250);
            try (var pool = new HikariDataSource(config)) {
                try (var a = pool.getConnection(); var b = pool.getConnection()) {
                    if (!a.isValid(1) || !b.isValid(1)) throw new AssertionError("Pool not ready");
                }
                for (int round = 0; round <= 5; round++) {
                    for (var cap : (round % 2 == 0 ? List.of(8, 2) : List.of(2, 8))) {
                        int jobs = 16;
                        var timeouts = new AtomicInteger();
                        long[] waitNs = new long[jobs];
                        long start = System.nanoTime();
                        new DeliveryExecutor(DeliveryExecutor.Strategy.VIRTUAL, cap)
                                .run(IntStream.range(0, jobs).boxed().iterator(), i -> {
                                    long requested = System.nanoTime();
                                    try (var c = pool.getConnection()) {
                                        waitNs[i] = System.nanoTime() - requested;
                                        try (var s = c.prepareStatement("select ?, pg_sleep(0.15)")) {
                                            s.setInt(1, i);
                                            try (var r = s.executeQuery()) {
                                                if (!r.next() || r.getInt(1) != i) throw new AssertionError("Wrong DB result");
                                            }
                                        }
                                    } catch (SQLTransientConnectionException e) {
                                        waitNs[i] = System.nanoTime() - requested;
                                        timeouts.incrementAndGet();
                                    } catch (java.sql.SQLException e) { throw new IllegalStateException(e); }
                                });
                        double elapsed = (System.nanoTime() - start) / 1e9;
                        if (cap == 2 && timeouts.get() != 0) throw new AssertionError("Bounded admission timed out");
                        try (var recovered = pool.getConnection()) {
                            if (!recovered.isValid(1)) throw new AssertionError("Connection did not recover");
                        }
                        Arrays.sort(waitNs);
                        if (round > 0) rows.add(Map.of("round",round,"poolSize",2,"inFlight",cap,"jobs",jobs,
                                "acquireTimeoutMs",250,"holdMs",150,"timeouts",timeouts.get(),"elapsedSeconds",elapsed,
                                "acquireP95Ms",waitNs[(int)Math.ceil(.95 * jobs)-1]/1e6,
                                "successfulPerSecond",(jobs-timeouts.get())/elapsed));
                    }
                }
            }
        }
        new JsonMapper().writeValue(java.nio.file.Path.of(args[0]).toFile(), rows);
    }
}
