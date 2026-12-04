package io.ledgersplice;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.json.JsonMapper;

/** Compare first attempts against a two-slot mock bank. Production retries are tested separately. */
public final class BankPressureStudy {
    public static void main(String[] args) throws Exception {
        var json = new JsonMapper();
        String expected = FeedReader.digest(RulesTest.fixture("demo-v1/bank.csv"));
        var registry = new SimpleMeterRegistry();
        try (var bank = new BankClient(args[0], "", 5, registry)) {
            for (int round = 0; round <= 5; round++) {
                for (int cap : round % 2 == 0 ? List.of(8,2) : List.of(2,8)) {
                    int jobs = 16;
                    var rejected = new AtomicInteger();
                    long[] times = new long[jobs];
                    long begin = System.nanoTime();
                    new DeliveryExecutor(DeliveryExecutor.Strategy.VIRTUAL, cap).run(IntStream.range(0,jobs).boxed().iterator(), i -> {
                        long start = System.nanoTime();
                        try {
                            if (!expected.equals(FeedReader.digest(bank.fetch("pressure-" + i, 8192)))) throw new AssertionError("Wrong response");
                        } catch (BankClient.Failure fail) {
                            if (!fail.throttle) throw fail;
                            rejected.incrementAndGet();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(e);
                        } finally { times[i] = System.nanoTime() - start; }
                    });
                    Arrays.sort(times);
                    if (cap == 2 && rejected.get() != 0) throw new AssertionError("Unexpected throttle at advertised capacity");
                    if (round > 0) System.out.println(json.writeValueAsString(Map.of("round",round,"inFlight",cap,"bankSlots",2,
                            "delayMs",100,"jobs",jobs,"throttled",rejected.get(),"p99FirstAttemptMs",times[jobs-1]/1e6,
                            "elapsedSeconds",(System.nanoTime()-begin)/1e9)));
                }
            }
        } finally { registry.close(); }
    }
}
