package io.ledgersplice;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
class Queries {
    private final JdbcTemplate db;
    Queries(JdbcTemplate db) { this.db = db; }

    private static final String RUN = """
            SELECT id,dataset_id,merchant_id,business_date,as_of,completed_at,item_count,strategy,bank_source,
                   convert_from(manifest,'UTF8')::jsonb ->> 'ruleVersion' AS rule_version
            FROM reconciliation_run
            """;
    List<Map<String,Object>> runs(int page) {
        return db.queryForList(RUN + " ORDER BY completed_at DESC,id DESC LIMIT 50 OFFSET ?", offset(page));
    }
    Map<String,Object> run(UUID id) {
        var runs = db.queryForList(RUN + " WHERE id=?", id);
        if (runs.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Run does not exist");
        return runs.getFirst();
    }
    List<Map<String,Object>> intakes(int page) {
        return db.queryForList("SELECT i.*, j.attempts, j.next_at, j.deadline, j.state AS bank_state FROM ingestion i LEFT JOIN bank_job j ON j.dataset_id=i.delivery ORDER BY i.updated_at DESC,i.delivery LIMIT 50 OFFSET ?", offset(page));
    }
    List<Map<String,Object>> counts(UUID id) {
        return db.queryForList("SELECT classification, count(*) AS total FROM reconciliation_item WHERE run_id=? GROUP BY classification ORDER BY classification",id);
    }
    List<Map<String,Object>> items(UUID id, Matching.Category category, int page) {
        String sql = "SELECT transaction_id,classification,difference_minor,late,evidence FROM reconciliation_item WHERE run_id=? ";
        String order = " ORDER BY transaction_id LIMIT 50 OFFSET ?";
        if (category == null) return db.queryForList(sql + order, id, offset(page));
        return db.queryForList(sql + "AND classification=?" + order, id, category.name(), offset(page));
    }
    List<Map<String,Object>> events(String id, int page) {
        return db.queryForList("SELECT at,state,attempt,detail FROM bank_job_event WHERE dataset_id=? ORDER BY event_id DESC LIMIT 50 OFFSET ?", id, offset(page));
    }
    List<Map<String,Object>> reportPage(UUID id, Matching.Category category, String after) {
        String name = category == null ? null : category.name();
        return db.queryForList("""
                SELECT transaction_id,classification,difference_minor,late,evidence FROM reconciliation_item
                WHERE run_id=? AND (cast(? as text) IS NULL OR classification=?)
                  AND (cast(? as text) IS NULL OR transaction_id>?)
                ORDER BY transaction_id LIMIT 400
                """, id,name,name,after,after);
    }
    private long offset(int page) {
        if (page < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid page");
        return 50L * page;
    }
}
