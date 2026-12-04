package io.ledgersplice;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import static io.ledgersplice.Manifest.require;

final class FeedReader {
    private static final String COMMON = "merchant_id,business_date,external_transaction_id,source_event_id,";
    private static final String PLATFORM = COMMON + "source_version,status,gross_minor,currency,business_at,available_at";
    private static final String BANK = COMMON + "settlement_ref,status,net_minor,fee_minor,currency,settled_at,available_at";

    record Input(List<Matching.Platform> platform, List<Matching.Bank> bank) {}

    static List<Matching.Item> read(Manifest m, byte[] platform, byte[] bank) throws IOException {
        var input = parse(m, platform, bank);
        if (m.settlementCalendar() != null) {
            var zone = java.time.ZoneId.of(m.scope().timezone());
            return Matching.reconcile(input.platform(),input.bank(),m.asOf(),time -> m.settlementCalendar().due(time,zone));
        }
        return Matching.reconcile(input.platform(), input.bank(), m.asOf());
    }

    static Input parse(Manifest m, byte[] platform, byte[] bank) throws IOException {
        var platforms = rows(m, "platform", platform, PLATFORM, r -> {
            String status = r.get("status");
            require(Set.of("CAPTURED","CANCELLED","DECLINED").contains(status), "Invalid platform status");
            long version = Long.parseLong(r.get("source_version"));
            require(version > 0, "Invalid platform version");
            Instant when = Instant.parse(r.get("business_at"));
            require(!when.isAfter(Instant.parse(r.get("available_at"))), "Business timestamp after availability");
            return new Matching.Platform(r.get("external_transaction_id"), r.get("source_event_id"), version,
                    status, amount(m, r, "gross_minor"), r.get("currency"), when);
        });
        var banks = rows(m, "bank", bank, BANK, r -> {
            String status = r.get("status");
            require(Set.of("SETTLED","PROCESSING","REJECTED").contains(status), "Invalid bank status");
            boolean settled = status.equals("SETTLED");
            Instant when = settled ? Instant.parse(r.get("settled_at")) : null;
            require(!settled || !when.isAfter(Instant.parse(r.get("available_at"))), "Settlement after availability");
            return new Matching.Bank(r.get("external_transaction_id"), r.get("source_event_id"), id(r, "settlement_ref"),
                    status, settled ? amount(m, r, "net_minor") : null, settled ? amount(m, r, "fee_minor") : null,
                    r.get("currency"), when);
        });
        return new Input(platforms, banks);
    }

    private static <T> List<T> rows(Manifest m, String side, byte[] bytes, String headers, Function<CSVRecord,T> mapper) throws IOException {
        var source = m.sources().get(side);
        require(digest(bytes).equals(source.sha256()), side + " checksum mismatch");
        var utf8 = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
        var format = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).get();
        var seen = new HashMap<String,List<String>>();
        var output = new ArrayList<T>();
        try (var csv = format.parse(new StringReader(utf8.toString()))) {
            require(csv.getHeaderNames().equals(List.of(headers.split(","))), side + " CSV header mismatch");
            int count = 0;
            for (var row : csv) {
                require(++count <= Manifest.MAX_ROWS && row.isConsistent(), side + " invalid row format or count");
                require(row.get("merchant_id").equals(m.scope().merchantId()) && row.get("business_date").equals(m.scope().businessDate().toString()), "Row outside manifest scope");
                require(m.currencyMinorUnits().containsKey(row.get("currency")), "Undeclared currency");
                id(row, "external_transaction_id");
                var previous = seen.putIfAbsent(id(row, "source_event_id"), row.toList());
                require(previous == null || previous.equals(row.toList()), "Conflicting source event");
                T record = mapper.apply(row);
                if (previous == null && !Instant.parse(row.get("available_at")).isAfter(m.asOf())) output.add(record);
            }
            require(count == source.rawRows(), side + " row count mismatch");
        }
        return output;
    }

    private static String id(CSVRecord row, String field) {
        String value = row.get(field);
        require(!value.isBlank() && value.length() <= 160 && value.chars().noneMatch(Character::isISOControl), "Invalid identifier");
        return value;
    }
    private static long amount(Manifest manifest, CSVRecord row, String field) {
        long value = Long.parseLong(row.get(field));
        require(value >= 0 || manifest.stripeSandbox(), "Negative amount in v1");
        return value;
    }
    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
