package io.ledgersplice;

import java.util.UUID;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;

@Controller
class Console {
    private final Queries queries;
    Console(Queries queries) { this.queries = queries; }

    @GetMapping("/")
    String overview(@RequestParam(defaultValue="0") int page, Model model) {
        model.addAttribute("runs", queries.runs(page));
        model.addAttribute("intakes", queries.intakes(0));
        model.addAttribute("page", page);
        return "overview";
    }

    @GetMapping("/runs/{id}")
    String detail(@PathVariable UUID id, @RequestParam(required=false) Matching.Category category,
                  @RequestParam(defaultValue="0") int page, Model model) {
        model.addAttribute("run", queries.run(id));
        model.addAttribute("counts", queries.counts(id));
        model.addAttribute("items", queries.items(id, category, page));
        model.addAttribute("categories", Matching.Category.values());
        model.addAttribute("selected", category);
        model.addAttribute("page", page);
        return "detail";
    }
}
