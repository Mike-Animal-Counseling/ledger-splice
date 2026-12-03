package io.ledgersplice;

import java.time.*;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CalendarTest {
    static final ZoneId ZONE = ZoneId.of("America/New_York");
    static final SettlementCalendar CALENDAR = new SettlementCalendar(LocalDate.parse("2026-01-01"),
            LocalDate.parse("2026-12-31"),1,LocalTime.of(17,0),Set.of(LocalDate.parse("2026-03-09")));
    @Test void weekendHolidayAndDstUseTheLocalSettlementDate() {
        CALENDAR.validate();
        assertEquals(Instant.parse("2026-03-10T21:00:00Z"),CALENDAR.due(Instant.parse("2026-03-06T23:00:00Z"),ZONE));
        assertEquals(Instant.parse("2026-11-02T22:00:00Z"),CALENDAR.due(Instant.parse("2026-10-30T15:00:00Z"),ZONE));
    }
    @Test void versionTwoManifestUsesItsBusinessCalendarInTheRealReader() throws Exception {
        var mapper = new tools.jackson.databind.json.JsonMapper();
        var root = (tools.jackson.databind.node.ObjectNode)mapper.readTree(RulesTest.fixture("demo-v1/manifest.json"));
        root.put("schemaVersion",2);
        root.put("calendarVersion","shop-2026-v1");
        ((tools.jackson.databind.node.ObjectNode)root.get("scope")).put("timezone",ZONE.getId());
        root.set("settlementCalendar",mapper.valueToTree(CALENDAR));
        Manifest m = mapper.treeToValue(root,Manifest.class);
        m.validate("demo-v1");
        var result = FeedReader.read(m,RulesTest.fixture("demo-v1/platform.csv"),RulesTest.fixture("demo-v1/bank.csv"));
        var t02 = result.stream().filter(item -> item.key().equals("T02")).findFirst().orElseThrow();
        assertEquals(Matching.Category.PENDING_SETTLEMENT,t02.category());
    }

    @Test void missingCalendarCoverageCannotProduceAMissingBankFinding() {
        assertThrows(Manifest.InvalidDelivery.class,()->CALENDAR.due(Instant.parse("2026-12-31T13:00:00Z"),ZONE));
    }
}
