package io.ledgersplice;

import java.time.*;
import java.util.Set;
import static io.ledgersplice.Manifest.require;

/** Manifest-scoped calendar; the raw definition is retained alongside the completed run. */
record SettlementCalendar(LocalDate validFrom, LocalDate validThrough, int businessDays,
                          LocalTime cutoff, Set<LocalDate> holidays) {
    void validate() {
        require(validFrom != null && validThrough != null && !validThrough.isBefore(validFrom)
                && businessDays >= 1 && businessDays <= 30 && cutoff != null
                && holidays != null && holidays.size() <= 500, "Invalid settlement calendar definition");
        for (var holiday : holidays) require(holiday != null && covered(holiday), "Holiday outside calendar coverage");
    }

    Instant due(Instant businessTime, ZoneId zone) {
        LocalDate date = businessTime.atZone(zone).toLocalDate();
        require(covered(date), "Transaction outside calendar coverage");
        int remaining = businessDays;
        while (remaining > 0) {
            date = date.plusDays(1);
            require(covered(date), "Settlement outside calendar coverage");
            if (date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY
                    && !holidays.contains(date)) remaining--;
        }
        return date.atTime(cutoff).atZone(zone).toInstant();
    }

    private boolean covered(LocalDate date) {
        return !date.isBefore(validFrom) && !date.isAfter(validThrough);
    }
}
