package io.ledgersplice;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class IntakeMetrics {
    private final JdbcTemplate db;
    private final AtomicLong waiting;
    private final AtomicLong rejected;
    private final AtomicLong oldest;
    private final AtomicLong lastRead;
    IntakeMetrics(JdbcTemplate db, MeterRegistry meters) {
        this.db = db;
        waiting = meters.gauge("ledger.intake.waiting",new AtomicLong());
        rejected = meters.gauge("ledger.intake.rejected",new AtomicLong());
        oldest = meters.gauge("ledger.intake.oldest.wait.seconds",new AtomicLong());
        lastRead = meters.gauge("ledger.intake.sample.timestamp.seconds",new AtomicLong());
    }

    @Scheduled(fixedDelayString="${ledger.metrics-ms:30000}")
    void sample() {
        db.query("""
                SELECT count(*) FILTER(WHERE state='WAITING'),count(*) FILTER(WHERE state='REJECTED'),
                   coalesce(extract(epoch FROM now()-min(updated_at) FILTER(WHERE state='WAITING')),0)::bigint
                FROM ingestion WHERE state IN ('WAITING','REJECTED')
                """, rs -> {
            waiting.set(rs.getLong(1)); rejected.set(rs.getLong(2)); oldest.set(rs.getLong(3));
        });
        lastRead.set(Instant.now().getEpochSecond());
    }
}
