package io.ledgersplice;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.springframework.web.bind.annotation.*;

@RestController
class Report {
    private final Queries queries;
    Report(Queries queries) { this.queries = queries; }

    @GetMapping("/api/v1/runs/{id}/report.csv")
    void export(@PathVariable UUID id, @RequestParam(required=false) Matching.Category category,
                HttpServletResponse response) throws IOException {
        queries.run(id);
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader("Content-Disposition","attachment; filename=\"ledger-" + id + ".csv\"");
        try (CSVPrinter csv = new CSVPrinter(response.getWriter(),CSVFormat.RFC4180)) {
            csv.printRecord("transaction_id","classification","difference_minor","late","evidence");
            String after = null;
            do {
                var batch = queries.reportPage(id,category,after);
                if (batch.isEmpty()) break;
                for (var row : batch) {
                    after = (String)row.get("transaction_id");
                    csv.printRecord(cell(after),row.get("classification"),row.get("difference_minor"),
                            row.get("late"),cell((String)row.get("evidence")));
                }
                csv.flush();
            } while (true);
        }
    }

    static String cell(String text) {
        String trimmed = text.stripLeading();
        if ((!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0)
                || (!text.isEmpty() && Character.isISOControl(text.charAt(0)))) return "'" + text;
        return text;
    }
}
