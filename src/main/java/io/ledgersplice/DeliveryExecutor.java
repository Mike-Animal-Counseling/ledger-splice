package io.ledgersplice;

import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.Iterator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class DeliveryExecutor {
    enum Strategy { SEQUENTIAL, FIXED, VIRTUAL }
    final Strategy strategy;
    private final int capacity;
    DeliveryExecutor(@Value("${ledger.strategy:SEQUENTIAL}") Strategy strategy,
                     @Value("${ledger.concurrency:2}") int capacity) {
        if (capacity < 1 || capacity > 8) throw new IllegalArgumentException("Concurrency must be between 1 and 8");
        this.strategy = strategy;
        this.capacity = capacity;
    }

    private final java.util.concurrent.locks.ReentrantLock scanning = new java.util.concurrent.locks.ReentrantLock();

    <T> void run(Iterator<T> entries, Consumer<T> action) throws InterruptedException {
        scanning.lockInterruptibly();
        try {
            dispatch(entries, action);
        } finally {
            scanning.unlock();
        }
    }

    private <T> void dispatch(Iterator<T> entries, Consumer<T> action) throws InterruptedException {
        if (strategy == Strategy.SEQUENTIAL) {
            while (entries.hasNext() && !Thread.currentThread().isInterrupted()) action.accept(entries.next());
            return;
        }
        try (var pool = strategy == Strategy.VIRTUAL ? Executors.newVirtualThreadPerTaskExecutor()
                                                       : Executors.newFixedThreadPool(capacity)) {
            var completed = new ExecutorCompletionService<Void>(pool);
            int outstanding = 0;
            try {
                while (entries.hasNext() || outstanding > 0) {
                    while (outstanding < capacity && entries.hasNext()) {
                        T entry = entries.next();
                        completed.submit(() -> { action.accept(entry); return null; });
                        outstanding++;
                    }
                    completed.take().get();
                    outstanding--;
                }
            } catch (ExecutionException ex) {
                throw new IllegalStateException("Delivery worker failed", ex.getCause());
            } finally {
                pool.shutdownNow();
            }
        }
    }
}
