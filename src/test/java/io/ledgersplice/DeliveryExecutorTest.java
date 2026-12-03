package io.ledgersplice;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;

class DeliveryExecutorTest {
    @ParameterizedTest @EnumSource(DeliveryExecutor.Strategy.class)
    void completesEveryTaskWithBoundedConcurrency(DeliveryExecutor.Strategy strategy) throws Exception {
        var executor = new DeliveryExecutor(strategy,3);
        var completed = ConcurrentHashMap.<Integer>newKeySet();
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        executor.run(IntStream.range(0,64).boxed().iterator(), i -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            try { Thread.sleep(3); } catch (InterruptedException e) { throw new AssertionError(e); }
            active.decrementAndGet();
            assertTrue(completed.add(i));
            assertEquals(strategy == DeliveryExecutor.Strategy.VIRTUAL, Thread.currentThread().isVirtual());
        });
        assertEquals(64,completed.size());
        assertTrue(peak.get() <= (strategy == DeliveryExecutor.Strategy.SEQUENTIAL ? 1 : 3));
    }
}
