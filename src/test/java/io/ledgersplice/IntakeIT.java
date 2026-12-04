package io.ledgersplice;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;
import static io.ledgersplice.RulesTest.fixture;
import static org.junit.jupiter.api.Assertions.*;

@Testcontainers
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties={"ledger.initial-delay-ms=86400000", "OPERATOR_PASSWORD=integration-test-only"})
class IntakeIT {
    @Container static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");
    @TempDir static Path inbox;
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("ledger.inbox", inbox::toString);
    }
    @Autowired Intake intake;
    @Autowired JdbcTemplate db;
    @Autowired RunStore store;
    @LocalServerPort int port;

    @BeforeEach void reset() throws Exception {
        db.execute("TRUNCATE ingestion,reconciliation_run,reconciliation_item");
        try (var paths = Files.walk(inbox)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList()) {
                if (!path.equals(inbox)) Files.delete(path);
            }
        }
    }
    Path delivery(String... files) throws Exception {
        Path dir = Files.createDirectories(inbox.resolve("demo-v1"));
        for (String name : files) Files.write(dir.resolve(name),fixture("demo-v1/" + name));
        return dir;
    }
    int count(String table) { return db.queryForObject("SELECT count(*) FROM " + table,Integer.class); }
    String state() { return db.queryForObject("SELECT state FROM ingestion",String.class); }

    @Test void incompleteThenConcurrentReplayThenChangedVersion() throws Exception {
        var dir = delivery("manifest.json","platform.csv");
        intake.scan();
        assertEquals("WAITING", state());
        assertEquals(0, count("reconciliation_run"));
        delivery("bank.csv");
        try (var pool = Executors.newFixedThreadPool(3)) {
            var futures = pool.invokeAll(Collections.nCopies(3, () -> { intake.scan(); return true; }));
            for (var future : futures) future.get();
        }
        intake.scan();
        assertEquals(1,count("reconciliation_run"));
        assertEquals(12,count("reconciliation_item"));
        assertEquals("COMPLETED",state());
        Files.writeString(dir.resolve("manifest.json")," ",StandardOpenOption.APPEND);
        intake.scan();
        assertEquals("REJECTED",state());
        assertEquals(12,count("reconciliation_item"));
    }

    @Test void stripeExampleReconcilesSignedRefundThroughApiAndPreservesV1() throws Exception {
        var process = new ProcessBuilder("./ledger", "stripe", "example", "--inbox", inbox.toString())
                .redirectErrorStream(true).start();
        assertEquals(0, process.waitFor(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        intake.scan();
        intake.scan();
        assertEquals(1, count("reconciliation_run"));
        String id = db.queryForObject("SELECT id::text FROM reconciliation_run", String.class);
        var csv = get("/api/v1/runs/" + id + "/report.csv", true);
        assertEquals(200, csv.statusCode());
        assertTrue(csv.body().contains("ch_Example,MATCHED,0"));
        assertTrue(csv.body().contains("re_Example,MATCHED,0"));
        assertTrue(csv.body().contains("gross -2000"));
        assertTrue(csv.body().contains("fee 300"));
        assertTrue(get("/runs/" + id, true).body().contains("Stripe balance availability time"));
        Path dir = inbox.resolve("stripe-example-po_Example");
        var json = new JsonMapper();
        var legacy = json.readValue(Files.readString(dir.resolve("manifest.json"))
                .replace("stripe-sandbox-v1", "v1"), Manifest.class);
        assertThrows(Manifest.InvalidDelivery.class, () -> FeedReader.parse(legacy,
                Files.readAllBytes(dir.resolve("platform.csv")), Files.readAllBytes(dir.resolve("bank.csv"))));
    }

    @Test void exhaustedConnectionPoolRecoversOnNextScan() throws Exception {
        delivery("manifest.json", "platform.csv", "bank.csv");
        var pool = db.getDataSource().unwrap(com.zaxxer.hikari.HikariDataSource.class);
        var held = new ArrayList<java.sql.Connection>();
        try {
            for (int i = 0; i < pool.getMaximumPoolSize(); i++) held.add(pool.getConnection());
            assertThrows(org.springframework.jdbc.CannotGetJdbcConnectionException.class, intake::scan);
        } finally {
            for (var connection : held) connection.close();
        }
        assertEquals(0, count("reconciliation_run"));
        intake.scan();
        intake.scan();
        assertEquals(1, count("reconciliation_run"));
        assertEquals(12, count("reconciliation_item"));
    }

    @Test void checksumFailureCanBeRepaired() throws Exception {
        var dir = delivery("manifest.json","platform.csv","bank.csv");
        Files.writeString(dir.resolve("bank.csv"),"bad");
        intake.scan();
        assertEquals("REJECTED",state());
        assertEquals(0,count("reconciliation_item"));
        delivery("bank.csv");
        intake.scan();
        assertEquals("COMPLETED",state());
    }

    @Test void sealedEmptyBankAndCorrectionPreserveBothSnapshots() throws Exception {
        Path dir = delivery("manifest.json","platform.csv","bank.csv");
        var mapper = new JsonMapper();
        var manifest = (tools.jackson.databind.node.ObjectNode)mapper.readTree(Files.readAllBytes(dir.resolve("manifest.json")));
        var bank = (tools.jackson.databind.node.ObjectNode)manifest.get("sources").get("bank");
        String header = Files.readAllLines(dir.resolve("bank.csv")).getFirst() + "\n";
        byte[] empty = header.getBytes(StandardCharsets.UTF_8);
        Files.write(dir.resolve("bank.csv"),empty);
        bank.put("sha256",FeedReader.digest(empty));
        bank.put("rawRows",0);
        bank.put("complete",false);
        Files.write(dir.resolve("manifest.json"),mapper.writeValueAsBytes(manifest));
        intake.scan();
        assertEquals("WAITING",state());
        assertEquals(0,count("reconciliation_run"));
        bank.put("complete",true);
        Files.write(dir.resolve("manifest.json"),mapper.writeValueAsBytes(manifest));
        intake.scan();
        assertEquals(1,count("reconciliation_run"));
        int oldItems = count("reconciliation_item");
        assertEquals(11,oldItems);

        Path correction = Files.createDirectory(inbox.resolve("correction-v2"));
        Files.copy(dir.resolve("platform.csv"),correction.resolve("platform.csv"));
        Files.write(correction.resolve("bank.csv"),fixture("demo-v1/bank.csv"));
        var corrected = (tools.jackson.databind.node.ObjectNode)mapper.readTree(fixture("demo-v1/manifest.json"));
        corrected.put("datasetId","correction-v2");
        Files.write(correction.resolve("manifest.json"),mapper.writeValueAsBytes(corrected));
        intake.scan();
        assertEquals(2,count("reconciliation_run"));
        assertEquals(oldItems + 12,count("reconciliation_item"));
    }

    @Test @org.springframework.transaction.annotation.Transactional
    void sqlJoinAndJavaAgreeOnEveryBusinessKey() throws Exception {
        var manifest = new JsonMapper().readValue(fixture("demo-v1/manifest.json"),Manifest.class);
        var input = FeedReader.parse(manifest,fixture("demo-v1/platform.csv"),fixture("demo-v1/bank.csv"));
        var expected = Matching.reconcile(input.platform(),input.bank(),manifest.asOf());
        var actual = SqlComparison.run(db,manifest,input);
        assertEquals(expected.size(),actual.size());
        for (int index=0; index<expected.size(); index++) {
            var e = expected.get(index);
            var a = actual.get(index);
            assertEquals(e.key(),a.get("key"));
            assertEquals(e.category().name(),a.get("classification"));
            assertEquals(String.valueOf(e.difference()),String.valueOf(a.get("difference_minor")));
            assertEquals(e.late(),a.get("late"));
        }
    }

    @Test void databaseFailureRollsBackRunAndAllItems() throws Exception {
        byte[] manifest = fixture("demo-v1/manifest.json");
        var parsed = new JsonMapper().readValue(manifest, Manifest.class);
        var item = new Matching.Item("same-key",Matching.Category.MATCHED,null,false,"test");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> store.publish(parsed,
                FeedReader.digest(manifest),manifest,new byte[0],new byte[0],List.of(item,item)));
        assertEquals(0,count("reconciliation_run"));
        assertEquals(0,count("reconciliation_item"));
        assertEquals(0,count("ingestion"));
    }

    @Test void operatorApiAndPagesAreAuthenticatedAndFilterCorrectly() throws Exception {
        delivery("manifest.json","platform.csv","bank.csv");
        intake.scan();
        String id = db.queryForObject("SELECT id::text FROM reconciliation_run",String.class);
        assertEquals(401,get("/api/v1/runs",false).statusCode());
        assertEquals(200,get("/actuator/health/readiness",false).statusCode());
        assertTrue(get("/",true).body().contains("demo-v1"));
        var page = get("/runs/" + id + "?category=AMOUNT_MISMATCH",true);
        assertEquals(200,page.statusCode());
        assertTrue(page.body().contains("T04"));
        assertFalse(page.body().contains("T01"));
        var csv = get("/api/v1/runs/" + id + "/report.csv?category=AMOUNT_MISMATCH",true);
        assertEquals(200,csv.statusCode());
        assertTrue(csv.body().contains("T04,AMOUNT_MISMATCH,100"));
        assertFalse(csv.body().contains("T01"));
        assertEquals("'  =sensitive",Report.cell("  =sensitive"));
        var json = get("/api/v1/runs/" + id + "/items?category=AMOUNT_MISMATCH",true);
        var rows = new JsonMapper().readTree(json.body());
        assertEquals(1,rows.size());
        assertEquals(100,rows.get(0).get("difference_minor").asInt());
    }
    @Test void workbenchDefaultsToEnglishAndPersistsChineseAcrossFilteredPages() throws Exception {
        delivery("manifest.json", "platform.csv", "bank.csv");
        intake.scan();
        var handler = new java.net.CookieManager();
        try (var client = HttpClient.newBuilder().cookieHandler(handler).build()) {
            String overview = request(client, "/", true).body();
            assertTrue(overview.contains("lang=\"en\""));
            assertTrue(overview.contains("Completed runs"));
            String id = db.queryForObject("SELECT id::text FROM reconciliation_run", String.class);
            String detail = "/runs/" + id + "?category=AMOUNT_MISMATCH";
            var localized = request(client, detail + "&page=0&lang=zh-CN", true);
            assertEquals(200, localized.statusCode(), localized.body());
            assertTrue(localized.body().contains("lang=\"zh-CN\""));
            assertTrue(localized.body().contains("金额不一致"));
            assertTrue(localized.body().contains("手续费 300"));
            assertTrue(localized.body().contains("category=AMOUNT_MISMATCH&amp;page=0&amp;lang=en"));
            assertTrue(request(client, "/", true).body().contains("快照已完成对账"));
            assertTrue(request(client, detail, true).body().contains("判定依据"));
            var missingRun = request(client, "/runs/" + java.util.UUID.randomUUID(), true, "text/html");
            assertEquals(404, missingRun.statusCode());
            assertTrue(missingRun.body().contains("无法完成请求"), missingRun.body());
            var csv = request(client, "/api/v1/runs/" + id + "/report.csv?category=AMOUNT_MISMATCH", true);
            assertTrue(csv.body().contains("T04,AMOUNT_MISMATCH,100"));
            assertTrue(request(client, detail + "&lang=en", true).body().contains("Export CSV"));
            assertTrue(request(client, "/", true).body().contains("Completed runs"));
            assertTrue(request(client, "/?lang=unsupported", true).body().contains("lang=\"en\""));
        }
    }

    private HttpResponse<String> get(String path, boolean authenticate) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return request(client, path, authenticate);
        }
    }

    private HttpResponse<String> request(HttpClient client, String path, boolean authenticate) throws Exception {
        return request(client, path, authenticate, "*/*");
    }

    private HttpResponse<String> request(HttpClient client, String path, boolean authenticate, String accept) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Accept-Language", "zh-CN").header("Accept", accept);
        if (authenticate) {
            var credentials = "operator:integration-test-only".getBytes(StandardCharsets.UTF_8);
            request.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(credentials));
        }
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
