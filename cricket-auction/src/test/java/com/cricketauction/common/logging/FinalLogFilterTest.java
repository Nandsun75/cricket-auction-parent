package com.cricketauction.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import com.cricketauction.TestcontainersConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.MDC;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@ExtendWith(OutputCaptureExtension.class)
class FinalLogFilterTest {

    @LocalServerPort
    int port;

    @Test
    void writesExactlyOneMaskedFinalLogPerRequestAndEchoesRequestId(CapturedOutput output) throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auctions?phone=9876543210"))
                        .header("X-Request-Id", "test-req-1")
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"IPL\",\"password\":\"hunter2\"}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().firstValue("X-Request-Id")).contains("test-req-1");
        assertThat(response.body()).contains("\"errorCode\":\"UNAUTHENTICATED\"").contains("\"requestId\":\"test-req-1\"");

        List<String> finalLogs = Arrays.stream(output.getOut().split("\\R"))
                .filter(line -> line.contains("\"logType\":\"final_log\"") && line.contains("test-req-1"))
                .toList();
        assertThat(finalLogs).hasSize(1);
        String line = finalLogs.getFirst();
        assertThat(line)
                .contains("\"status\":401")
                .contains("\"path\":\"/api/v1/auctions\"")
                .contains("\"durationMs\":")
                .contains("\"code\":\"UNAUTHENTICATED\"")
                .contains("\"type\":\"auth\"")
                .contains("\"threads\":")
                .doesNotContain("hunter2")
                .doesNotContain("9876543210");
    }

    @Test
    void generatesRequestIdWhenHeaderMissingOrUnsafe() {
        assertThat(FinalLogFilter.resolveRequestId(null)).hasSize(36);
        assertThat(FinalLogFilter.resolveRequestId("bad id\nwith newline")).hasSize(36);
        assertThat(FinalLogFilter.resolveRequestId("abc-123")).isEqualTo("abc-123");
    }

    @Test
    void taskDecoratorPropagatesContextAndMdcToOtherThreads() throws Exception {
        RequestLogContext context = new RequestLogContext("req-async");
        FinalLog.bind(context);
        MDC.put("requestId", "req-async");
        try {
            AtomicReference<String> mdcSeen = new AtomicReference<>();
            Runnable task = new ContextPropagatingTaskDecorator().decorate(() -> {
                mdcSeen.set(MDC.get("requestId"));
                FinalLog.event("async", "bulk-upload.row");
            });
            CompletableFuture.runAsync(task).get();

            assertThat(mdcSeen.get()).isEqualTo("req-async");
            assertThat(context.events()).singleElement()
                    .satisfies(e -> assertThat(e).containsEntry("name", "bulk-upload.row"));
            assertThat(context.threads()).hasSizeGreaterThanOrEqualTo(2);
        } finally {
            FinalLog.clear();
            MDC.clear();
        }
    }
}
