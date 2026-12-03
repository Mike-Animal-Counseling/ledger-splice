package io.ledgersplice;

import java.io.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class RulesTest {
    static byte[] fixture(String name) throws IOException {
        try (var stream = RulesTest.class.getResourceAsStream("/" + name)) {
            return java.util.Objects.requireNonNull(stream, name).readAllBytes();
        }
    }
    @Test void everyGoldenRowMatchesEvidenceAndFlags() throws IOException {
        var m = new JsonMapper().readValue(fixture("demo-v1/manifest.json"), Manifest.class);
        m.validate("demo-v1");
        var items = FeedReader.read(m, fixture("demo-v1/platform.csv"), fixture("demo-v1/bank.csv"));
        var format = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).get();
        try (var csv = format.parse(new StringReader(new String(fixture("expected.csv"), StandardCharsets.UTF_8)))) {
            var expected = csv.getRecords();
            assertEquals(expected.size(), items.size());
            for (int i = 0; i < expected.size(); i++) {
                var row = expected.get(i);
                var item = items.get(i);
                assertEquals(row.get("external_transaction_id"), item.key());
                assertEquals(row.get("primary_result"), item.category().name(), item.key());
                assertEquals(row.get("difference_minor"), item.difference() == null ? "" : item.difference().toString());
                assertEquals(row.get("flag").equals("LATE_SETTLEMENT"), item.late());
            }
        }
    }

    @Test void feesAndNetAmountsCannotOverflowTheDifference() {
        Instant now = Instant.parse("2026-12-01T12:00:00Z");
        var p = new Matching.Platform("a","p",1,"CAPTURED",0,"USD",now);
        var b = new Matching.Bank("a","b","ref","SETTLED",Long.MAX_VALUE,Long.MAX_VALUE,"USD",now);
        assertEquals(BigInteger.valueOf(Long.MAX_VALUE).multiply(BigInteger.valueOf(-2)),
                Matching.reconcile(List.of(p),List.of(b),now).getFirst().difference());
    }
}
