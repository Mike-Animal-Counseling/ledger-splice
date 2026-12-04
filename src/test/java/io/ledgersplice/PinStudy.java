package io.ledgersplice;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.ReentrantLock;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordingFile;
import tools.jackson.databind.json.JsonMapper;

/** Separate uncontended locks isolate carrier pinning from ordinary monitor contention. */
public final class PinStudy {
    public static void main(String[] args) throws Exception {
        Path file = Path.of(args[0]);
        String variant = args[1];
        var rounds = new ArrayList<Double>();
        try (var rec = new Recording()) {
            rec.enable("jdk.VirtualThreadPinned").withThreshold(Duration.ofMillis(1)).withStackTrace();
            rec.start();
            for (int round = 0; round <= 3; round++) {
                long begin = System.nanoTime();
                try (var ex = Executors.newVirtualThreadPerTaskExecutor()) {
                    var futures = new ArrayList<Future<?>>();
                    for (int i = 0; i < 8; i++) {
                        final var lock = new ReentrantLock();
                        futures.add(ex.submit(() -> {
                            if (variant.equals("monitor")) {
                                synchronized (lock) { Thread.sleep(50); }
                            } else {
                                lock.lock();
                                try { Thread.sleep(50); } finally { lock.unlock(); }
                            }
                            return null;
                        }));
                    }
                    for (var f : futures) f.get();
                }
                if (round > 0) rounds.add((System.nanoTime()-begin)/1e6);
            }
            rec.stop();
            rec.dump(file);
        }
        long pinned = RecordingFile.readAllEvents(file).stream()
                .filter(e -> e.getEventType().getName().equals("jdk.VirtualThreadPinned")).count();
        System.out.println(new JsonMapper().writeValueAsString(Map.of("jdk",Runtime.version().toString(),
                "variant",variant,"elapsedMs",rounds,"pinnedIncludingWarmup",pinned,"tasksPerRound",8,"parkMs",50)));
    }
}
