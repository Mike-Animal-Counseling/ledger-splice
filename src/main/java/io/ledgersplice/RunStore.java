package io.ledgersplice;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import static io.ledgersplice.Manifest.require;

@Repository
class RunStore {
    private final JdbcTemplate db;
    RunStore(JdbcTemplate db) { this.db = db; }

    boolean alreadyCommitted(String id, String hash) {
        var hashes = db.queryForList("SELECT manifest_hash FROM reconciliation_run WHERE dataset_id=?", String.class, id);
        if (hashes.isEmpty()) return false;
        require(hashes.getFirst().equals(hash), "Dataset ID already sealed with a different manifest");
        return true;
    }

    @Transactional
    public void publish(Manifest m, String hash, byte[] manifest, byte[] platform, byte[] bank, List<Matching.Item> items) {
        publish(m, hash, manifest, platform, bank, items, "SEQUENTIAL", "FILE");
    }

    @Transactional
    public void publish(Manifest m, String hash, byte[] manifest, byte[] platform, byte[] bank,
                        List<Matching.Item> items, String strategy, String source) {
        UUID runId = UUID.randomUUID();
        int inserted = db.update("""
                INSERT INTO reconciliation_run(id,dataset_id,manifest_hash,merchant_id,business_date,as_of,manifest,platform_csv,bank_csv,item_count,strategy,bank_source)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(dataset_id) DO NOTHING
                """, runId, m.datasetId(), hash, m.scope().merchantId(), m.scope().businessDate(), Timestamp.from(m.asOf()),
                manifest, platform, bank, items.size(), strategy, source);
        if (inserted == 0) {
            alreadyCommitted(m.datasetId(), hash);
        } else {
            db.batchUpdate("INSERT INTO reconciliation_item VALUES (?,?,?,?,?,?)", items, 400, (ps, item) -> {
                ps.setObject(1, runId);
                ps.setString(2, item.key());
                ps.setString(3, item.category().name());
                ps.setBigDecimal(4, item.difference() == null ? null : new java.math.BigDecimal(item.difference()));
                ps.setBoolean(5, item.late());
                ps.setString(6, item.evidence());
            });
        }
        intake(m.datasetId(), "COMPLETED", "Snapshot reconciled");
    }

    void intake(String delivery, String state, String detail) {
        db.update("""
                INSERT INTO ingestion(delivery,state,detail) VALUES (?,?,?)
                ON CONFLICT(delivery) DO UPDATE SET state=excluded.state, detail=excluded.detail, updated_at=now()
                WHERE (ingestion.state, ingestion.detail) IS DISTINCT FROM (excluded.state, excluded.detail)
                """, delivery, state, detail);
    }
}
