package io.ledgersplice;

import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

final class Matching {
    enum Category { MATCHED, MISSING_BANK, MISSING_PLATFORM, AMOUNT_MISMATCH, DUPLICATE, STATUS_MISMATCH,
                    PENDING_SETTLEMENT, CURRENCY_MISMATCH }
    record Platform(String key, String event, long version, String status, long gross, String currency, Instant businessAt) {}
    record Bank(String key, String event, String reference, String status, Long net, Long fee, String currency, Instant settledAt) {}
    record Item(String key, Category category, BigInteger difference, boolean late, String evidence) {}

    static List<Item> reconcile(List<Platform> platform, List<Bank> bank, Instant asOf) {
        return reconcile(platform,bank,asOf,time -> time.plus(Duration.ofDays(1)));
    }

    static List<Item> reconcile(List<Platform> platform, List<Bank> bank, Instant asOf,
                                java.util.function.UnaryOperator<Instant> settlementDue) {
        var platforms = platform.stream().collect(java.util.stream.Collectors.groupingBy(Platform::key));
        var banks = bank.stream().collect(java.util.stream.Collectors.groupingBy(Bank::key));
        var keys = new TreeSet<>(platforms.keySet());
        keys.addAll(banks.keySet());
        List<Item> items = new ArrayList<>(keys.size());
        for (String key : keys) {
            var candidates = platforms.getOrDefault(key, List.of());
            var current = candidates;
            if (candidates.size() > 1) {
                long newest = candidates.stream().mapToLong(Platform::version).max().orElseThrow();
                current = candidates.stream().filter(row -> row.version() == newest).toList();
            }
            items.add(match(key, current, banks.getOrDefault(key, List.of()), asOf, settlementDue));
        }
        return items;
    }

    private static Item match(String key, List<Platform> platforms, List<Bank> banks, Instant asOf,
                              java.util.function.UnaryOperator<Instant> settlementDue) {
        if (platforms.size() > 1 || banks.size() > 1) {
            return new Item(key, Category.DUPLICATE, null, false, "Platform candidates: " + platforms.size() + "; bank candidates: " + banks.size());
        }
        if (platforms.isEmpty()) return new Item(key, Category.MISSING_PLATFORM, null, false, "Bank reference " + banks.getFirst().reference());
        Platform p = platforms.getFirst();
        Bank b = banks.isEmpty() ? null : banks.getFirst();
        if (!p.status().equals("CAPTURED")) {
            return new Item(key, b == null ? Category.MATCHED : Category.STATUS_MISMATCH, null, false,
                    "Platform " + p.status() + "; bank " + (b == null ? "absent" : b.status()));
        }
        Instant due = settlementDue.apply(p.businessAt());
        if (b != null && b.status().equals("REJECTED")) {
            return new Item(key, Category.STATUS_MISMATCH, null, false, "Bank rejected captured transaction");
        }
        if (b == null || b.status().equals("PROCESSING")) {
            return new Item(key, asOf.isBefore(due) ? Category.PENDING_SETTLEMENT : Category.MISSING_BANK, null, false,
                    "Due " + due + "; bank " + (b == null ? "absent" : b.status()));
        }
        boolean late = b.settledAt().isAfter(due);
        if (!p.currency().equals(b.currency())) {
            return new Item(key, Category.CURRENCY_MISMATCH, null, late, p.currency() + " / " + b.currency());
        }
        BigInteger difference = BigInteger.valueOf(p.gross()).subtract(BigInteger.valueOf(b.net())).subtract(BigInteger.valueOf(b.fee()));
        String evidence = p.currency() + " gross " + p.gross() + " − bank net " + b.net()
                + " − fee " + b.fee() + " = " + difference + " · " + b.reference();
        return new Item(key, difference.signum() == 0 ? Category.MATCHED : Category.AMOUNT_MISMATCH, difference, late, evidence);
    }
}
