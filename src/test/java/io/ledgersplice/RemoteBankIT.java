package io.ledgersplice;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;
import static io.ledgersplice.RulesTest.fixture;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@SpringBootTest(properties={"ledger.initial-delay-ms=86400000","OPERATOR_PASSWORD=integration-only","bank.max-attempts=2","bank.timeout-seconds=1"})
class RemoteBankIT {
    @Container static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");
    @TempDir static Path inbox;
    static HttpServer server;
    static final AtomicInteger requests = new AtomicInteger();
    static volatile int status;
    static volatile long delay;
    @BeforeAll static void startBank() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/statements/demo-v1/bank.csv", e -> {
            requests.incrementAndGet();
            try (e) {
                byte[] data = fixture("demo-v1/bank.csv");
                e.getResponseHeaders().set("Retry-After","3");
                e.sendResponseHeaders(status,data.length);
                try { Thread.sleep(delay); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                e.getResponseBody().write(data);
            }
        });
        server.start();
    }
    @AfterAll static void stopBank() { server.stop(0); }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("ledger.inbox", inbox::toString);
        r.add("bank.base-url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
    }
    @Autowired BankJobs jobs;
    @Autowired Intake intake;
    @Autowired JdbcTemplate db;
    @Autowired JsonMapper json;
    @BeforeEach void reset() {
        db.execute("TRUNCATE bank_job_event,bank_job,ingestion,reconciliation_run,reconciliation_item");
        status = 200; delay = 0; requests.set(0);
    }
    void scan() {
        intake.process("demo-v1",(name,limit) -> {
            assertNotEquals("bank.csv",name);
            return fixture("demo-v1/" + name);
        });
    }
    String state() { return db.queryForObject("SELECT state FROM bank_job",String.class); }
    void advance() { db.update("UPDATE bank_job SET next_at=clock_timestamp()-interval '1 second'"); }

    @Test void throttledFetchResumesOnceAfterRetryAfter() {
        status = 429;
        scan(); scan();
        assertEquals(1,requests.get());
        assertEquals("RETRY",state());
        assertTrue(db.queryForObject("SELECT next_at > clock_timestamp()+interval '2 seconds' FROM bank_job",Boolean.class));
        advance(); status=200;
        scan(); scan();
        assertEquals("DONE",state());
        assertEquals(2,requests.get());
        assertEquals(12,db.queryForObject("SELECT count(*) FROM reconciliation_item",Integer.class));
    }
    @Test void streamingTimeoutAndPersistentFailureStopAtBudget() {
        delay = 2200;
        scan();
        assertEquals("RETRY",state());
        delay=0; status=503; advance();
        scan(); scan();
        assertEquals("FAILED",state());
        assertEquals(2,db.queryForObject("SELECT attempts FROM bank_job",Integer.class));
        assertEquals(0,db.queryForObject("SELECT count(*) FROM reconciliation_run",Integer.class));
    }
    @Test void nonTransientHttpErrorIsTerminal() {
        status=403;
        scan(); scan();
        assertEquals("FAILED",state());
        assertEquals(1,requests.get());
    }
    @Test void expiredWorkersCannotCommitAfterRecovery() throws Exception {
        byte[] raw = fixture("demo-v1/manifest.json");
        var m = json.readValue(raw, Manifest.class);
        String hash = FeedReader.digest(raw);
        var first = jobs.claim("demo-v1",hash);
        assertNull(jobs.claim("demo-v1",hash));
        advance();
        var recovered = jobs.claim("demo-v1",hash);
        assertNotEquals(first.owner(),recovered.owner());
        jobs.complete(first,m,hash,raw,new byte[0],new byte[0],List.of(),"SEQUENTIAL");
        jobs.fail(first,"late worker",false,Duration.ZERO);
        assertEquals("FETCHING",state());
        assertEquals(0,db.queryForObject("SELECT count(*) FROM reconciliation_run",Integer.class));
        var platform = fixture("demo-v1/platform.csv");
        var bank = fixture("demo-v1/bank.csv");
        jobs.complete(recovered,m,hash,raw,platform,bank,FeedReader.read(m,platform,bank),"SEQUENTIAL");
        assertEquals("DONE",state());
    }
    @Test void cancellationFencesActiveAttemptAndOperatorCanRestart() throws Exception {
        byte[] raw = fixture("demo-v1/manifest.json");
        var claim = jobs.claim("demo-v1",FeedReader.digest(raw));
        assertTrue(jobs.cancel("demo-v1"));
        jobs.fail(claim,"old response",true,Duration.ZERO);
        scan();
        assertEquals(0,requests.get());
        assertEquals("CANCELLED",state());
        assertTrue(jobs.retry("demo-v1"));
        scan();
        assertEquals("DONE",state());
        assertEquals(List.of("FETCHING","CANCELLED","RETRY","FETCHING","DONE"),
            db.queryForList("SELECT state FROM bank_job_event ORDER BY event_id",String.class));
    }

    @Test void oversizedReplyIsPermanentAndOriginRejectsCleartextSecrets() {
        String url = "http://127.0.0.1:"+server.getAddress().getPort();
        var registry = new SimpleMeterRegistry();
        try (var client = new BankClient(url,"",2,registry)) {
            var failure = assertThrows(BankClient.Failure.class,()->client.fetch("demo-v1",16));
            assertFalse(failure.retry);
            assertThrows(IllegalArgumentException.class,()->new BankClient(url,"token",2,registry));
        }
    }
}
