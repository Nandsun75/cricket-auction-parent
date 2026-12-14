package com.cricketauction.functional;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.cricketauction.functional.TeamTestHelper.TestUser;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * HTTP-only helpers and fixtures for the FEAT-005 (bulk upload of players) functional tests.
 * Owned by the functional-tester agent; never imports application classes.
 */
final class BulkUploadTestHelper {

    static final String XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    static final List<String> FULL_HEADER = List.of("firstName", "lastName", "role", "phone", "basePrice");
    static final int MAX_FILE_BYTES = 5_242_880;
    static final String DUPLICATE_PHONE_MESSAGE = "phone already used by another player in this auction";
    static final String ROUND_MESSAGE = "must be a round number such as 1,000, 2,000 or 5,000";

    private BulkUploadTestHelper() {}

    // ---------------------------------------------------------------- paths

    static String bulkPath(String auctionId) {
        return PlayerTestHelper.playersPath(auctionId) + "/bulk";
    }

    static String jobPath(String auctionId, Object jobId) {
        return bulkPath(auctionId) + "/" + jobId;
    }

    // ---------------------------------------------------------------- files

    /** A workbook with {@code header} in row 1 and {@code rows} from row 2 (null row = blank row). */
    static byte[] xlsx(List<String> header, List<List<Object>> rows) {
        return XlsxBuilder.workbook().sheet("Players", header, rows).build();
    }

    @SafeVarargs
    static byte[] xlsx(List<String> header, List<Object>... rows) {
        return xlsx(header, Arrays.asList(rows));
    }

    static List<Object> row(Object... cells) {
        return new ArrayList<>(Arrays.asList(cells));
    }

    /** {@code count} valid rows (no phone) using the full header: "First{i}", "Last", BATSMAN, -, 1000. */
    static List<List<Object>> validRows(int count, String prefix) {
        List<List<Object>> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            rows.add(row(prefix + letterName(i), "Last", "Batsman", null, 1000));
        }
        return rows;
    }

    /** {@code count} rows that fail on firstName (blank) but are player rows (role filled). */
    static List<List<Object>> invalidRows(int count) {
        List<List<Object>> rows = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            rows.add(row(null, "Last", "Batsman", null, 1000));
        }
        return rows;
    }

    static byte[] validFile(int rows) {
        return xlsx(FULL_HEADER, validRows(rows, "P"));
    }

    /** Letters-only suffix so generated names never contain digits. */
    static String letterName(int i) {
        StringBuilder sb = new StringBuilder();
        int n = i;
        do {
            sb.append((char) ('a' + n % 26));
            n /= 26;
        } while (n > 0);
        return sb.toString();
    }

    static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- HTTP

    static Response upload(String token, String auctionId, byte[] file) {
        return upload(token, auctionId, file, "players.xlsx", XLSX_MIME);
    }

    static Response upload(String token, String auctionId, byte[] file, String fileName, String mime) {
        return given().auth().oauth2(token).multiPart("file", fileName, file, mime).post(bulkPath(auctionId));
    }

    static Response uploadWithoutToken(String auctionId, byte[] file) {
        return given().multiPart("file", "players.xlsx", file, XLSX_MIME).post(bulkPath(auctionId));
    }

    static Response getJob(String token, String auctionId, Object jobId) {
        return given().auth().oauth2(token).get(jobPath(auctionId, jobId));
    }

    /** Uploads expecting 202 and returns the job id. */
    static long submit(String token, String auctionId, byte[] file) {
        Response response = upload(token, auctionId, file);
        response.then().statusCode(202);
        return jobId(response);
    }

    static long jobId(Response response) {
        return ((Number) response.path("jobId")).longValue();
    }

    /** Polls GET every 0.5 s (AC-1) until the job is no longer RUNNING; fails after {@code timeoutMillis}. */
    static Response awaitFinished(String token, String auctionId, long jobId, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (true) {
            Response job = getJob(token, auctionId, jobId);
            job.then().statusCode(200);
            if (!"RUNNING".equals(job.path("status"))) {
                return job;
            }
            if (System.currentTimeMillis() > deadline) {
                fail("job %s still RUNNING after %s ms", jobId, timeoutMillis);
            }
            FunctionalTestSupport.sleepMillis(500);
        }
    }

    static Response awaitFinished(String token, String auctionId, long jobId) {
        return awaitFinished(token, auctionId, jobId, 30_000);
    }

    /** Uploads, expects 202, waits for the end and asserts it ended COMPLETED. */
    static Response importAndWait(String token, String auctionId, byte[] file) {
        long jobId = submit(token, auctionId, file);
        Response job = awaitFinished(token, auctionId, jobId);
        assertThat((String) job.path("status")).isEqualTo("COMPLETED");
        return job;
    }

    /** The job's errors as "row:field" strings. */
    static List<String> errorKeys(Response job) {
        List<Map<String, Object>> errors = job.path("errors");
        return errors.stream().map(e -> e.get("row") + ":" + e.get("field")).toList();
    }

    static List<Map<String, Object>> errors(Response job) {
        return job.path("errors");
    }

    static int intPath(Response response, String path) {
        return ((Number) response.path(path)).intValue();
    }

    // ---------------------------------------------------------------- players

    static List<Map<String, Object>> players(String token, String auctionId) {
        Response list = PlayerTestHelper.listPlayers(token, auctionId);
        list.then().statusCode(200);
        return list.path("$");
    }

    static Map<String, Object> playerNamed(String token, String auctionId, String firstName) {
        List<Map<String, Object>> matches =
                players(token, auctionId).stream().filter(p -> firstName.equals(p.get("firstName"))).toList();
        assertThat(matches).as("players named %s", firstName).hasSize(1);
        return matches.get(0);
    }

    static List<String> firstNames(String token, String auctionId) {
        return players(token, auctionId).stream().map(p -> (String) p.get("firstName")).toList();
    }

    /** Adds {@code count} players through single adds (FEAT-004), 8 at a time, expecting 201 each. */
    static void addPlayersQuickly(String token, String auctionId, int count) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<Response>> tasks = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String name = "Single" + letterName(i);
                tasks.add(() -> PlayerTestHelper.postPlayer(
                        token, auctionId, PlayerTestHelper.minimalPlayerBody(name, "BOWLER")));
            }
            for (Future<Response> future : pool.invokeAll(tasks)) {
                future.get().then().statusCode(201);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    static TestUser auctioneer() {
        return TeamTestHelper.registerUserAccount("Anil", "Owner");
    }

    static Response json(String token, String auctionId, Object body) {
        return given().auth().oauth2(token).contentType(ContentType.JSON).body(body).post(bulkPath(auctionId));
    }
}
