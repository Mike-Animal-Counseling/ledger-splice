package io.ledgersplice;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Claim and finish in short transactions. Remote I/O always happens between them. */
@Repository
class BankJobs {
    record Claim(String id, UUID owner, int attempt) {}
    private final JdbcTemplate db;
    private final int attempts;
    private final int deadlineSeconds;
    private final int leaseSeconds;
    private final RunStore runs;

    BankJobs(JdbcTemplate db, RunStore runs, @Value("${bank.max-attempts:5}") int attempts,
             @Value("${bank.deadline-seconds:900}") int deadlineSeconds,
             @Value("${bank.timeout-seconds:10}") int timeoutSeconds, @Value("${bank.lease-seconds:0}") int leaseSeconds) {
        if (attempts < 1 || attempts > 30 || deadlineSeconds < 1 || deadlineSeconds > 86400
                || timeoutSeconds < 1 || timeoutSeconds > 120) throw new IllegalArgumentException("Invalid bank retry budget");
        this.db = db;
        this.runs = runs;
        this.attempts = attempts;
        this.deadlineSeconds = deadlineSeconds;
        this.leaseSeconds = leaseSeconds == 0 ? timeoutSeconds + 60 : leaseSeconds;
        if (this.leaseSeconds <= timeoutSeconds || this.leaseSeconds > 600) throw new IllegalArgumentException("Invalid bank lease");
    }

    @Transactional
    public Claim claim(String id, String hash) {
        int expired = db.update("""
                UPDATE bank_job SET state='FAILED', detail='Fetch budget exhausted'
                WHERE dataset_id=? AND state IN ('FETCHING','RETRY')
                  AND (deadline <= clock_timestamp() OR (next_at <= clock_timestamp() AND attempts >= ?))
                """, id, attempts);
        if (expired > 0) runs.intake(id, "REJECTED", "Fetch budget exhausted");
        boolean cooling = Boolean.TRUE.equals(db.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM bank_cooldown WHERE not_before>clock_timestamp())", Boolean.class));
        if (cooling) {
            db.update("""
                    INSERT INTO ingestion(delivery,state,detail) VALUES (?,'WAITING','Bank rate limit cooldown')
                    ON CONFLICT(delivery) DO NOTHING
                    """,id);
            return null;
        }
        UUID token = UUID.randomUUID();
        List<Integer> result = db.queryForList("""
                INSERT INTO bank_job AS j(dataset_id,manifest_hash,state,attempts,owner,next_at,deadline,detail)
                VALUES (?,?,'FETCHING',1,?,clock_timestamp()+make_interval(secs=>?),clock_timestamp()+make_interval(secs=>?),'Fetching bank statement')
                ON CONFLICT(dataset_id) DO UPDATE SET state='FETCHING', attempts=j.attempts+1,
                    owner=excluded.owner,next_at=excluded.next_at,detail=excluded.detail
                WHERE j.manifest_hash=excluded.manifest_hash AND j.state IN ('FETCHING','RETRY')
                  AND j.next_at <= clock_timestamp() AND j.deadline > clock_timestamp() AND j.attempts < ?
                RETURNING attempts
                """, Integer.class, id, hash, token, leaseSeconds, deadlineSeconds, attempts);
        if (result.isEmpty()) {
            String existing = db.queryForObject("SELECT manifest_hash FROM bank_job WHERE dataset_id=?", String.class, id);
            Manifest.require(hash.equals(existing), "Remote delivery changed; use a new dataset ID");
            return null;
        }
        runs.intake(id, "WAITING", "Fetching bank statement");
        return new Claim(id, token, result.getFirst());
    }

    @Transactional
    public void fail(Claim claim, String detail, boolean transientFailure, Duration retryAfter) {
        fail(claim,detail,transientFailure,retryAfter,false);
    }

    @Transactional
    public void fail(Claim claim, String detail, boolean transientFailure, Duration retryAfter, boolean throttle) {
        long jitterMs = ThreadLocalRandom.current().nextLong(500, 1001) * (1L << Math.min(6, claim.attempt()-1));
        double delay = Math.max(jitterMs / 1000.0, Math.min(86401, retryAfter.toSeconds()));
        var state = db.queryForList("""
                UPDATE bank_job SET detail=?, next_at=clock_timestamp()+make_interval(secs=>?),
                  state=CASE WHEN ? AND attempts < ? AND clock_timestamp()+make_interval(secs=>?) < deadline
                             THEN 'RETRY' ELSE 'FAILED' END
                WHERE dataset_id=? AND owner=? AND state='FETCHING' RETURNING state
                """, String.class, detail, delay, transientFailure, attempts, delay, claim.id(), claim.owner());
        if (!state.isEmpty() && throttle) {
            db.update("""
                    INSERT INTO bank_cooldown(singleton,not_before) VALUES (true,clock_timestamp()+make_interval(secs=>?))
                    ON CONFLICT(singleton) DO UPDATE SET not_before=greatest(bank_cooldown.not_before,excluded.not_before)
                    """,delay);
        }
        if (!state.isEmpty()) runs.intake(claim.id(), state.getFirst().equals("RETRY") ? "WAITING" : "REJECTED", detail);
    }

    @Transactional
    public boolean cancel(String id) {
        int rows = db.update("""
                UPDATE bank_job SET state='CANCELLED',detail='Operator cancelled delivery'
                WHERE dataset_id=? AND state IN ('FETCHING','RETRY')
                """, id);
        if (rows == 1) runs.intake(id, "REJECTED", "Operator cancelled delivery");
        return rows == 1;
    }

    @Transactional
    public boolean retry(String id) {
        int rows = db.update("""
                UPDATE bank_job SET state='RETRY',attempts=0,detail='Operator requested retry',
                  next_at=clock_timestamp(),deadline=clock_timestamp()+make_interval(secs=>?)
                WHERE dataset_id=? AND state IN ('FAILED','CANCELLED')
                """, deadlineSeconds, id);
        if (rows == 1) runs.intake(id, "WAITING", "Operator requested retry");
        return rows == 1;
    }

    @Transactional
    public boolean complete(Claim claim, Manifest manifest, String hash, byte[] raw, byte[] platform, byte[] bank,
                         List<Matching.Item> items, String strategy) {
        int owned = db.update("""
                UPDATE bank_job SET state='DONE',detail='Committed' WHERE dataset_id=? AND owner=?
                AND state='FETCHING' AND least(deadline,next_at)>clock_timestamp()
                """, claim.id(), claim.owner());
        if (owned == 0) return false;
        runs.publish(manifest, hash, raw, platform, bank, items, strategy, "HTTP");
        return true;
    }
}
