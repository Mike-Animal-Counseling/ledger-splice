package io.ledgersplice;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import tools.jackson.databind.json.JsonMapper;

/** A command-line study of the production HTTP client, executor, CSV validation and matching path. */
public final class IoStudy {
    public static void main(String[] args) throws Exception {
        String endpoint = args[0];
        int jobs = Integer.parseInt(args[1]), repeats = Integer.parseInt(args[2]), concurrency = Integer.parseInt(args[3]);
        if (jobs < 1 || jobs > 10000 || repeats < 1 || repeats > 100) throw new IllegalArgumentException("Invalid study dimensions");
        var json = new JsonMapper();
        var manifest = json.readValue(RulesTest.fixture("demo-v1/manifest.json"),Manifest.class);
        byte[] platform = RulesTest.fixture("demo-v1/platform.csv");
        var baseline = FeedReader.read(manifest,platform,RulesTest.fixture("demo-v1/bank.csv"));
        String digest = FeedReader.digest(json.writeValueAsBytes(baseline));
        var registry = new SimpleMeterRegistry();
        try (var bank = new BankClient(endpoint,"",10,registry)) {
            for (int repeat=0; repeat<=repeats; repeat++) {
                var order = new ArrayList<>(List.of(DeliveryExecutor.Strategy.values()));
                Collections.rotate(order,repeat % order.size());
                for (var strategy : order) {
                    long[] latency = new long[jobs];
                    var failures = new AtomicInteger();
                    var executor = new DeliveryExecutor(strategy,concurrency);
                    var os = (com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();
                    long cpu = os.getProcessCpuTime(), gc = gcMillis(), started = System.nanoTime();
                    executor.run(IntStream.range(0,jobs).boxed().iterator(), index -> {
                        long begin = System.nanoTime();
                        try {
                            byte[] bytes = bank.fetch("study-"+index,8*1024*1024);
                            if (!FeedReader.read(manifest,platform,bytes).equals(baseline)) throw new IllegalStateException("Result mismatch");
                        } catch (Exception e) {
                            failures.incrementAndGet();
                            throw new IllegalStateException("Study failed",e);
                        } finally { latency[index] = System.nanoTime()-begin; }
                    });
                    double elapsed = (System.nanoTime()-started)/1e9;
                    if (repeat==0) continue;
                    Arrays.sort(latency);
                    var row = new LinkedHashMap<String,Object>();
                    row.put("jdk",Runtime.version().toString());
                    row.put("strategy",strategy); row.put("repeat",repeat); row.put("batches",jobs);
                    row.put("concurrency",strategy==DeliveryExecutor.Strategy.SEQUENTIAL?1:concurrency);
                    row.put("businessKeys",jobs*baseline.size()); row.put("errors",failures.get());
                    row.put("batchesPerSecond",jobs/elapsed); row.put("elapsedSeconds",elapsed);
                    row.put("p50Ms",percentile(latency,.50)); row.put("p95Ms",percentile(latency,.95)); row.put("p99Ms",percentile(latency,.99));
                    row.put("processCpuMs",(os.getProcessCpuTime()-cpu)/1e6); row.put("gcMs",gcMillis()-gc);
                    row.put("heapUsedBytes",ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
                    var peak = rssPeak();
                    if (peak.isPresent()) row.put("processRssPeakBytes",peak.getAsLong());
                    row.put("resultDigest",digest);
                    System.out.println(json.writeValueAsString(row));
                }
            }
        } finally { registry.close(); }
    }

    // Linux VmHWM is the process high-water mark since startup, including warm-up.
    private static OptionalLong rssPeak() throws java.io.IOException {
        var path = java.nio.file.Path.of("/proc/self/status");
        if (!java.nio.file.Files.isReadable(path)) return OptionalLong.empty();
        try (var lines = java.nio.file.Files.lines(path)) {
            return lines.filter(line -> line.startsWith("VmHWM:"))
                    .mapToLong(line -> Long.parseLong(line.split("\\s+")[1]) * 1024).findFirst();
        }
    }
    private static double percentile(long[] sorted, double p) {
        return sorted[(int)Math.ceil(p*sorted.length)-1]/1e6;
    }
    private static long gcMillis() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(gc->Math.max(gc.getCollectionTime(),0L)).sum();
    }
}
