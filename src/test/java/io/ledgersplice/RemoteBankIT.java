package io.ledgersplice;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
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
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={"ledger.initial-delay-ms=86400000","OPERATOR_PASSWORD=integration-only","bank.max-attempts=2","bank.timeout-seconds=1"})
class RemoteBankIT {
    @Container static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");
    @TempDir static Path inbox;
    static HttpServer server;
    static final java.util.concurrent.ExecutorService handlers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
    static final AtomicInteger requests = new AtomicInteger();
    static volatile int status;
    static volatile long delay;
    static volatile boolean truncate;
    @BeforeAll static void startBank() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/statements/demo-v1/bank.csv", e -> {
            requests.incrementAndGet();
            try (e) {
                byte[] data = fixture("demo-v1/bank.csv");
                e.getResponseHeaders().set("Retry-After","3");
                e.sendResponseHeaders(status,data.length);
                try { Thread.sleep(delay); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                e.getResponseBody().write(data, 0, truncate ? 64 : data.length);
            }
        });
        server.setExecutor(handlers);
        server.start();
    }
    @AfterAll static void stopBank() { server.stop(0); handlers.shutdownNow(); }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("ledger.inbox", inbox::toString);
        r.add("bank.base-url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
    }
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @Autowired BankJobs jobs;
    @Autowired Intake intake;
    @Autowired JdbcTemplate db;
    @Autowired JsonMapper json;
    @BeforeEach void reset() {
        db.execute("TRUNCATE bank_cooldown,bank_job_event,bank_job,ingestion,reconciliation_run,reconciliation_item");
        status = 200; delay = 0; truncate = false; requests.set(0);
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
        assertNull(jobs.claim("other-statement","0".repeat(64)));
        db.update("UPDATE bank_cooldown SET not_before=clock_timestamp()");
        advance(); status=200;
        scan(); scan();
        assertEquals("DONE",state());
        assertEquals(2,requests.get());
        assertEquals(12,db.queryForObject("SELECT count(*) FROM reconciliation_item",Integer.class));
    }
    @Test void brokenResponseRetriesWithoutPublishingPartialData() {
        truncate = true;
        scan();
        assertEquals("RETRY", state());
        assertEquals(0, db.queryForObject("SELECT count(*) FROM reconciliation_run", Integer.class));
        truncate = false;
        advance();
        scan();
        assertEquals("DONE", state());
        assertEquals(12, db.queryForObject("SELECT count(*) FROM reconciliation_item", Integer.class));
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

    @Test void operatorFormRequiresAuthenticationAndCsrf() throws Exception {
        status=503;
        scan();
        var cookies = new java.net.CookieManager(null,java.net.CookiePolicy.ACCEPT_ALL);
        var home = java.net.URI.create("http://127.0.0.1:"+port+"/");
        String auth = "Basic "+java.util.Base64.getEncoder().encodeToString(
                "operator:integration-only".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try (var http = java.net.http.HttpClient.newBuilder().cookieHandler(cookies).build()) {
            var handler = java.net.http.HttpResponse.BodyHandlers.ofString();
            var page = http.send(java.net.http.HttpRequest.newBuilder(home).header("Authorization",auth).build(),handler);
            assertEquals(200,page.statusCode());
            var token = java.util.regex.Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(page.body());
            assertTrue(token.find(),"CSRF field missing from rendered cancel form");
            var action = java.net.http.HttpRequest.newBuilder(home.resolve("/operations/demo-v1/cancel"))
                    .header("Authorization",auth).header("Content-Type","application/x-www-form-urlencoded");
            assertEquals(403,http.send(action.POST(java.net.http.HttpRequest.BodyPublishers.noBody()).build(),handler).statusCode());
            assertEquals("RETRY",state());
            var form = "_csrf="+java.net.URLEncoder.encode(token.group(1),java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(302,http.send(action.POST(java.net.http.HttpRequest.BodyPublishers.ofString(form)).build(),handler).statusCode());
            assertEquals("CANCELLED",state());
        }
    }

    @Test void killedJvmResumesItsPersistedClaimInANewProcess(@TempDir Path directory) throws Exception {
        Path stage = Files.createDirectories(directory.resolve("inbox/demo-v1"));
        for (String name : List.of("platform.csv","manifest.json")) Files.write(stage.resolve(name),fixture("demo-v1/"+name));
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-Xmx140m","-XX:ActiveProcessorCount=2","-jar","target/ledger-splice-0.1.0.jar");
        var env = builder.environment();
        env.put("LEDGER_INBOX",stage.getParent().toString());
        env.put("SPRING_PROFILES_ACTIVE","daily");
        env.put("BANK_BASE_URL","http://127.0.0.1:"+server.getAddress().getPort());
        env.put("DATABASE_URL",postgres.getJdbcUrl()); env.put("DATABASE_USER",postgres.getUsername());
        env.put("DATABASE_PASSWORD",postgres.getPassword()); env.put("OPERATOR_PASSWORD","integration-worker");
        env.put("PORT","0"); env.put("POLL_MS","100"); env.put("BANK_TIMEOUT_SECONDS","3"); env.put("BANK_LEASE_SECONDS","6");
        builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(directory.resolve("worker.log").toFile()));
        delay = 5000;
        Process first = builder.start();
        try {
            await(() -> requests.get() > 0,first);
        } finally {
            first.destroyForcibly();
            assertTrue(first.waitFor(10,TimeUnit.SECONDS));
        }
        assertEquals("FETCHING",state());
        delay=0;
        Process second = builder.start();
        try {
            await(() -> "DONE".equals(state()),second);
            assertEquals(2,db.queryForObject("SELECT attempts FROM bank_job",Integer.class));
            assertEquals(1,db.queryForObject("SELECT count(*) FROM reconciliation_run",Integer.class));
            assertEquals(12,db.queryForObject("SELECT count(*) FROM reconciliation_item",Integer.class));
        } finally {
            second.destroy();
            if (!second.waitFor(10,TimeUnit.SECONDS)) second.destroyForcibly().waitFor();
        }
    }

    private static void await(BooleanSupplier result,Process worker) throws InterruptedException {
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        while (worker.isAlive() && System.nanoTime()<deadline) {
            if (result.getAsBoolean()) return;
            Thread.sleep(100);
        }
        fail("Worker exited or exceeded its deadline");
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
