package io.ledgersplice;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Currency;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

record Manifest(String datasetId, int schemaVersion, String ruleVersion, boolean synthetic, Scope scope,
                Instant asOf, String calendarVersion, Map<String, Integer> currencyMinorUnits, Map<String, Feed> sources,
                SettlementCalendar settlementCalendar) {
    static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");
    static final int MAX_ROWS = 20_000;

    record Scope(String merchantId, LocalDate businessDate, String timezone) {}
    record Feed(String file, Integer rawRows, Integer partsExpected, Integer partsReceived,
                Boolean complete, Instant coverageUntil, String sha256) {}

    boolean stripeSandbox() { return "stripe-sandbox-v1".equals(ruleVersion); }

    void validate(String delivery) {
        require(datasetId != null && IDENTIFIER.matcher(datasetId).matches() && datasetId.equals(delivery), "Invalid delivery ID");
        require((schemaVersion == 1 || schemaVersion == 2) && ("v1".equals(ruleVersion) || (stripeSandbox() && synthetic)), "Unsupported schema or rule version");
        require(scope != null && scope.merchantId() != null && IDENTIFIER.matcher(scope.merchantId()).matches()
                && scope.businessDate() != null && scope.timezone() != null && asOf != null, "Invalid scope or cutoff");
        if (schemaVersion == 2) {
            require(settlementCalendar != null && calendarVersion != null && IDENTIFIER.matcher(calendarVersion).matches(),
                    "Missing calendar definition or version");
            java.time.ZoneId.of(scope.timezone());
            settlementCalendar.validate();
        } else {
            require("UTC".equals(scope.timezone()) && settlementCalendar == null, "Invalid v1 calendar");
            require(Set.of("demo-utc-24h-v1", "utc-24h-v1").contains(calendarVersion == null ? "" : calendarVersion),
                "Unsupported settlement calendar");
        }
        require(currencyMinorUnits != null && !currencyMinorUnits.isEmpty(), "Missing currency definitions");
        for (var entry : currencyMinorUnits.entrySet()) {
            Currency currency = Currency.getInstance(entry.getKey());
            require(entry.getValue() != null && currency.getDefaultFractionDigits() == entry.getValue(), "Invalid currency scale");
        }
        require(sources != null && sources.keySet().equals(Set.of("platform","bank")), "Expected platform and bank feeds");
        for (String side : sources.keySet()) {
            Feed feed = sources.get(side);
            require(feed != null && (side + ".csv").equals(feed.file()), "Invalid source filename");
            require(feed.partsExpected() != null && feed.partsExpected() == 1 && feed.partsReceived() != null
                    && feed.partsReceived() >= 0 && feed.partsReceived() <= 1 && feed.complete() != null, "Invalid delivery parts");
            if (!feed.complete() || feed.partsReceived() != 1 || feed.coverageUntil() == null || feed.coverageUntil().isBefore(asOf)) {
                throw new Waiting("Waiting for complete " + side + " coverage");
            }
            require(feed.rawRows() != null && feed.rawRows() >= 0 && feed.rawRows() <= MAX_ROWS
                    && feed.sha256() != null && feed.sha256().matches("[0-9a-f]{64}"), "Invalid row count or SHA-256");
        }
    }

    static void require(boolean condition, String reason) {
        if (!condition) throw new InvalidDelivery(reason);
    }
    static final class InvalidDelivery extends RuntimeException {
        InvalidDelivery(String reason) { super(reason); }
    }
    static final class Waiting extends RuntimeException {
        Waiting(String reason) { super(reason); }
    }
}
