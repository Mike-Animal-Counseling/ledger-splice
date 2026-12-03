package io.ledgersplice;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;

/** Executes the co-located-data baseline within the caller's PostgreSQL transaction. */
final class SqlComparison {
    record Sample(List<Map<String,Object>> rows,double loadMs,double queryMs) {}

    static List<Map<String,Object>> run(JdbcTemplate db, Manifest m, FeedReader.Input input) throws Exception {
        return measure(db,m,input).rows();
    }

    static Sample measure(JdbcTemplate db, Manifest m, FeedReader.Input input) throws Exception {
        String sql = new String(RulesTest.fixture("sql/baseline.sql"),StandardCharsets.UTF_8);
        long begin = System.nanoTime();
        db.execute("CREATE TEMP TABLE baseline_platform(key text,version bigint,status text,gross bigint,currency text,business_at timestamptz) ON COMMIT DROP");
        db.execute("CREATE TEMP TABLE baseline_bank(key text,status text,net bigint,fee bigint,currency text,settled_at timestamptz) ON COMMIT DROP");
        db.batchUpdate("INSERT INTO baseline_platform VALUES(?,?,?,?,?,?)",input.platform(),400,(ps,p)->{
            ps.setString(1,p.key()); ps.setLong(2,p.version()); ps.setString(3,p.status()); ps.setLong(4,p.gross());
            ps.setString(5,p.currency()); ps.setTimestamp(6,Timestamp.from(p.businessAt()));
        });
        db.batchUpdate("INSERT INTO baseline_bank VALUES(?,?,?,?,?,?)",input.bank(),400,(ps,b)->{
            ps.setString(1,b.key()); ps.setString(2,b.status()); ps.setObject(3,b.net()); ps.setObject(4,b.fee());
            ps.setString(5,b.currency()); ps.setTimestamp(6,b.settledAt()==null?null:Timestamp.from(b.settledAt()));
        });
        long loaded = System.nanoTime();
        var rows = db.queryForList(sql,Timestamp.from(m.asOf()));
        return new Sample(rows,(loaded-begin)/1e6,(System.nanoTime()-loaded)/1e6);
    }
}
