package io.ledgersplice;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Controller
class Operations {
    private final BankJobs jobs;
    Operations(BankJobs jobs) { this.jobs = jobs; }

    @PostMapping("/operations/{id}/cancel")
    String cancel(@PathVariable String id) {
        if (!jobs.cancel(id)) throw new ResponseStatusException(HttpStatus.CONFLICT,"Job cannot be cancelled");
        return "redirect:/";
    }

    @PostMapping("/operations/{id}/retry")
    String retry(@PathVariable String id) {
        if (!jobs.retry(id)) throw new ResponseStatusException(HttpStatus.CONFLICT,"Job cannot be retried");
        return "redirect:/";
    }
}
