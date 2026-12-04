package io.ledgersplice;

import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import java.util.stream.IntStream;
import org.apache.commons.csv.CSVFormat;
import tools.jackson.databind.json.JsonMapper;

/** The input is parsed once. Timed windows include matching, evidence generation and worker joins. */
public final class CpuStudy {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        var json = new JsonMapper();
        var manifest = json.readValue(Files.readAllBytes(dir.resolve("manifest.json")), Manifest.class);
        manifest.validate(dir.getFileName().toString());
        var input = FeedReader.parse(manifest, Files.readAllBytes(dir.resolve("platform.csv")), Files.readAllBytes(dir.resolve("bank.csv")));
        var expected = Matching.reconcile(input.platform(), input.bank(), manifest.asOf());
        try (var reader = Files.newBufferedReader(dir.resolve("expected.csv"));
             var csv = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get().parse(reader)) {
            int i = 0;
            for (var row : csv) {
                var item = expected.get(i++);
                if (!item.key().equals(row.get("external_transaction_id")) || !item.category().name().equals(row.get("primary_result"))
                        || !Objects.toString(item.difference(), "").equals(row.get("difference_minor"))
                        || item.late() != !row.get("flag").isEmpty()) throw new AssertionError("Golden mismatch at " + item.key());
            }
            if (i != expected.size()) throw new AssertionError("Missing golden rows");
        }
        var digest = FeedReader.digest(json.writeValueAsBytes(expected));
        var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        int jobs = 16;
        for (int round = -2; round <= 5; round++) {
            var strategies = new ArrayList<>(List.of(DeliveryExecutor.Strategy.values()));
            Collections.rotate(strategies, round);
            for (var strategy : strategies) {
                var results = new java.util.concurrent.atomic.AtomicReferenceArray<List<Matching.Item>>(jobs);
                var executor = new DeliveryExecutor(strategy, 2);
                long cpu = os.getProcessCpuTime();
                long start = System.nanoTime();
                executor.run(IntStream.range(0, jobs).boxed().iterator(), i ->
                        results.set(i, Matching.reconcile(input.platform(), input.bank(), manifest.asOf())));
                double elapsed = (System.nanoTime() - start) / 1e9;
                double cpuMs = (os.getProcessCpuTime() - cpu) / 1e6;
                for (int i = 0; i < jobs; i++) if (!expected.equals(results.get(i))) throw new AssertionError("Changed output");
                if (round > 0) System.out.println(json.writeValueAsString(Map.of(
                        "variant", args[1], "cpus", Integer.parseInt(args[2]), "strategy", strategy, "repeat", round,
                        "keys", jobs * expected.size(), "keysPerSecond", jobs * expected.size() / elapsed,
                        "elapsedSeconds", elapsed, "processCpuMs", cpuMs, "resultDigest", digest)));
            }
        }
    }
}
