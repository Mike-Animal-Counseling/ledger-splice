package io.ledgersplice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class LedgerSplice {
    public static void main(String[] args) {
        SpringApplication.run(LedgerSplice.class, args);
    }
}
