package io.ledgersplice;

import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component("inboxHealthIndicator")
class InboxHealth implements HealthIndicator {
    private final Path inbox;
    private final boolean demo;
    InboxHealth(@Value("${ledger.inbox}") Path inbox, Environment env) {
        this.inbox = inbox;
        this.demo = env.matchesProfiles("demo");
    }
    @Override public Health health() {
        return demo || (Files.isDirectory(inbox) && Files.isReadable(inbox) && Files.isExecutable(inbox))
                ? Health.up().build() : Health.down().withDetail("inbox", "unreadable").build();
    }
}
