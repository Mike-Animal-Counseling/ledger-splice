package io.ledgersplice;

import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
class Api {
    private final Queries queries;
    Api(Queries queries) { this.queries = queries; }
    @GetMapping("/runs")
    List<Map<String,Object>> runs(@RequestParam(defaultValue="0") int page) { return queries.runs(page); }
    @GetMapping("/ingestions")
    List<Map<String,Object>> ingestions(@RequestParam(defaultValue="0") int page) { return queries.intakes(page); }
    @GetMapping("/ingestions/{id}/events")
    List<Map<String,Object>> events(@PathVariable String id,@RequestParam(defaultValue="0") int page) { return queries.events(id,page); }
    @GetMapping("/runs/{id}")
    Map<String,Object> run(@PathVariable UUID id) {
        return Map.of("run", queries.run(id), "counts", queries.counts(id));
    }
    @GetMapping("/runs/{id}/items")
    List<Map<String,Object>> items(@PathVariable UUID id, @RequestParam(required=false) Matching.Category category,
                                   @RequestParam(defaultValue="0") int page) {
        queries.run(id);
        return queries.items(id, category, page);
    }
}
