package io.ledgersplice;

import java.nio.file.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/** Runs a pure SQL baseline on a disposable PostgreSQL instance using a sealed local delivery. */
public final class SqlStudy {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        var mapper = new JsonMapper();
        var manifest = mapper.readValue(Files.readAllBytes(dir.resolve("manifest.json")),Manifest.class);
        manifest.validate(dir.getFileName().toString());
        if (manifest.schemaVersion()!=1) throw new IllegalArgumentException("SQL baseline requires v1 calendar");
        var input = FeedReader.parse(manifest,Files.readAllBytes(dir.resolve("platform.csv")),Files.readAllBytes(dir.resolve("bank.csv")));
        var golden = Matching.reconcile(input.platform(),input.bank(),manifest.asOf());
        try (var postgres = new PostgreSQLContainer("postgres:17-alpine")) {
            postgres.start();
            var source = new DriverManagerDataSource(postgres.getJdbcUrl(),postgres.getUsername(),postgres.getPassword());
            var db = new JdbcTemplate(source);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
            var results = new ArrayList<Map<String,Object>>();
            for (int repeat=0; repeat<=5; repeat++) {
                var sample = tx.execute(status -> {
                    try { return SqlComparison.measure(db,manifest,input); }
                    catch (Exception e) { throw new IllegalStateException(e); }
                });
                var rows = Objects.requireNonNull(sample).rows();
                if (rows.size()!=golden.size()) throw new IllegalStateException("SQL row count mismatch");
                for (int i=0; i<golden.size(); i++) {
                    var e=golden.get(i);
                    var r=rows.get(i);
                    if (!e.key().equals(r.get("key")) || !e.category().name().equals(r.get("classification"))
                            || !Objects.equals(String.valueOf(e.difference()),String.valueOf(r.get("difference_minor")))
                            || !Objects.equals(e.late(),r.get("late"))) throw new IllegalStateException("SQL result mismatch");
                }
                if (repeat>0) results.add(Map.of("repeat",repeat,"keys",rows.size(),"loadMs",sample.loadMs(),"queryAndReadMs",sample.queryMs()));
            }
            Files.writeString(Path.of(args[1]),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(results)+"\n");
        }
    }
}
