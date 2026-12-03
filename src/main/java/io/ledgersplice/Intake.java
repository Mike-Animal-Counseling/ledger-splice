package io.ledgersplice;

import java.io.*;
import java.nio.file.*;
import java.time.DateTimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class Intake {
    private static final Logger log = LoggerFactory.getLogger(Intake.class);
    private static final int MAX_CSV = 8 * 1024 * 1024;
    private final RunStore store;
    private final JsonMapper json;
    private final Path inbox;
    private final boolean demo;

    Intake(RunStore store, JsonMapper json, Environment env, @Value("${ledger.inbox}") Path inbox) {
        this.store = store;
        this.json = json;
        this.inbox = inbox;
        this.demo = env.matchesProfiles("demo");
    }

    @Scheduled(initialDelayString="${ledger.initial-delay-ms:0}", fixedDelayString="${ledger.poll-ms}")
    public void scan() throws IOException {
        if (demo) {
            process("demo-v1", (name, limit) -> {
                try (var stream = new ClassPathResource("demo-v1/" + name).getInputStream()) {
                    return bounded(stream, limit);
                }
            });
            return;
        }
        try (var deliveries = Files.newDirectoryStream(inbox)) {
            for (Path dir : deliveries) {
                String id = dir.getFileName().toString();
                if (Manifest.IDENTIFIER.matcher(id).matches() && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
                    process(id, (name, limit) -> {
                        Path path = dir.resolve(name);
                        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) throw new Manifest.Waiting("Waiting for " + name);
                        Manifest.require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS), "Expected regular feed file");
                        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                            return bounded(stream, limit);
                        }
                    });
                }
            }
        }
    }

    interface Delivery { byte[] read(String name, int limit) throws IOException; }

    void process(String id, Delivery source) {
        try {
            byte[] manifest = source.read("manifest.json", 32 * 1024);
            String hash = FeedReader.digest(manifest);
            if (store.alreadyCommitted(id, hash)) {
                store.intake(id, "COMPLETED", "Snapshot reconciled");
                return;
            }
            Manifest m = json.readValue(manifest, Manifest.class);
            Manifest.require(m != null, "Empty manifest");
            m.validate(id);
            byte[] platform = source.read("platform.csv", MAX_CSV);
            byte[] bank = source.read("bank.csv", MAX_CSV);
            var items = FeedReader.read(m, platform, bank);
            store.publish(m, hash, manifest, platform, bank, items);
            log.info("Reconciled dataset={} items={}", id, items.size());
        } catch (Manifest.Waiting wait) {
            store.intake(id, "WAITING", wait.getMessage());
        } catch (Manifest.InvalidDelivery invalid) {
            store.intake(id, "REJECTED", invalid.getMessage());
        } catch (JacksonException | IllegalArgumentException | DateTimeException | IOException | UncheckedIOException invalid) {
            store.intake(id, "REJECTED", "Unreadable input or invalid field format");
        }
    }

    private static byte[] bounded(InputStream stream, int max) throws IOException {
        byte[] bytes = stream.readNBytes(max + 1);
        Manifest.require(bytes.length <= max, "Input exceeds size limit");
        return bytes;
    }
}
