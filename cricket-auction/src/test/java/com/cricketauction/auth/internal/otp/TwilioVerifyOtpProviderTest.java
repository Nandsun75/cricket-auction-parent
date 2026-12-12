package com.cricketauction.auth.internal.otp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cricketauction.auth.internal.SmsProperties;
import com.cricketauction.auth.internal.otp.OtpProvider.CheckResult;
import com.cricketauction.auth.internal.otp.OtpProvider.StartResult;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class TwilioVerifyOtpProviderTest {

    private static final String ACCOUNT_SID = "AC00000000000000000000000000000001";
    private static final String AUTH_TOKEN = "secret-auth-token-value";
    private static final String SERVICE_SID = "VA00000000000000000000000000000001";
    private static final String PHONE = "+919876543210";

    private HttpServer server;
    private int status;
    private String responseBody;
    private long delayMs;
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> lastAuth = new AtomicReference<>();
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeEach
    void setUp() throws IOException {
        status = 200;
        responseBody = "{}";
        delayMs = 0;
        calls.set(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        calls.incrementAndGet();
        lastPath.set(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
        lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
        lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        if (delayMs > 0) {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private SmsProperties smsProps(Duration callTimeout, Duration openDuration) {
        return new SmsProperties(SmsProperties.TWILIO_VERIFY, true, new SmsProperties.Fake(""),
                new SmsProperties.Twilio(ACCOUNT_SID, AUTH_TOKEN, SERVICE_SID,
                        "http://127.0.0.1:" + server.getAddress().getPort(),
                        callTimeout, Duration.ofMillis(300), Duration.ofSeconds(120),
                        new SmsProperties.Twilio.CircuitBreaker(10, 5, 50f, openDuration, 3)));
    }

    private TwilioCircuitBreaker newBreaker(SmsProperties sms, SimpleMeterRegistry meterRegistry) {
        DefaultListableBeanFactory bf = new DefaultListableBeanFactory();
        bf.registerSingleton("meterRegistry", meterRegistry);
        return new TwilioCircuitBreaker(sms, bf.getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class));
    }

    private TwilioVerifyOtpProvider newProvider(SmsProperties sms, TwilioCircuitBreaker breaker) {
        return new TwilioVerifyOtpProvider(sms, breaker, JsonMapper.builder().build());
    }

    @Test
    void startSendsBasicAuthAndRequiredFormFieldsAndReturnsSid(CapturedOutput output) {
        SmsProperties sms = smsProps(Duration.ofSeconds(2), Duration.ofSeconds(30));
        TwilioVerifyOtpProvider provider = newProvider(sms, newBreaker(sms, new SimpleMeterRegistry()));
        status = 201;
        responseBody = "{\"sid\":\"VE12345\",\"status\":\"pending\"}";

        StartResult result = provider.start(PHONE);

        assertThat(result).isEqualTo(new StartResult.Sent("VE12345"));
        assertThat(lastPath.get()).isEqualTo("POST /v2/Services/" + SERVICE_SID + "/Verifications");
        String expectedAuth = "Basic " + Base64.getEncoder().encodeToString(
                (ACCOUNT_SID + ":" + AUTH_TOKEN).getBytes(StandardCharsets.UTF_8));
        assertThat(lastAuth.get()).isEqualTo(expectedAuth);
        assertThat(parseForm(lastBody.get()))
                .containsEntry("To", PHONE)
                .containsEntry("Channel", "sms")
                .containsEntry("Locale", "en");
        assertThat(output.getOut()).doesNotContain(PHONE).doesNotContain(AUTH_TOKEN);
    }

    @Test
    void checkMapsApprovedPendingExpiredAndVerifyLocksWithoutLoggingCode(CapturedOutput output) {
        SmsProperties sms = smsProps(Duration.ofSeconds(2), Duration.ofSeconds(30));
        TwilioCircuitBreaker breaker = newBreaker(sms, new SimpleMeterRegistry());
        TwilioVerifyOtpProvider provider = newProvider(sms, breaker);

        status = 200;
        responseBody = "{\"sid\":\"VE1\",\"status\":\"approved\"}";
        assertThat(provider.check(PHONE, "654321")).isEqualTo(CheckResult.APPROVED);
        assertThat(lastPath.get()).isEqualTo("POST /v2/Services/" + SERVICE_SID + "/VerificationCheck");
        assertThat(parseForm(lastBody.get())).containsEntry("To", PHONE).containsEntry("Code", "654321");

        responseBody = "{\"sid\":\"VE1\",\"status\":\"pending\"}";
        assertThat(provider.check(PHONE, "111111")).isEqualTo(CheckResult.WRONG);

        status = 404;
        responseBody = "{\"code\":20404}";
        assertThat(provider.check(PHONE, "111111")).isEqualTo(CheckResult.EXPIRED);

        status = 429;
        responseBody = "{\"code\":60202,\"message\":\"Max check attempts reached\"}";
        assertThat(provider.check(PHONE, "111111")).isEqualTo(CheckResult.LOCKED);

        assertThat(breaker.state()).isEqualTo(State.CLOSED);
        assertThat(output.getOut()).doesNotContain("654321").doesNotContain("111111").doesNotContain(PHONE)
                .doesNotContain(AUTH_TOKEN);
    }

    @Test
    void startTreatsVerifyMaxSendAttemptsAsLockedAndAccount429AsFailure() {
        SmsProperties sms = smsProps(Duration.ofSeconds(2), Duration.ofSeconds(30));
        TwilioCircuitBreaker breaker = newBreaker(sms, new SimpleMeterRegistry());
        TwilioVerifyOtpProvider provider = newProvider(sms, breaker);

        status = 429;
        responseBody = "{\"code\":60203}";
        assertThat(provider.start(PHONE)).isEqualTo(new StartResult.Locked());

        status = 429;
        responseBody = "{\"code\":20429}";
        assertThatThrownBy(() -> provider.start(PHONE)).isInstanceOf(OtpProviderException.class);
    }

    @Test
    void timeoutCountsAsFailureAndDoesNotRetry() {
        SmsProperties sms = smsProps(Duration.ofMillis(150), Duration.ofSeconds(30));
        TwilioVerifyOtpProvider provider = newProvider(sms, newBreaker(sms, new SimpleMeterRegistry()));
        delayMs = 500;

        assertThatThrownBy(() -> provider.start(PHONE)).isInstanceOf(OtpProviderException.class);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void breakerOpensAfterFiveFailuresAndClosesAfterThreeTrialSuccessesAndExposesMetric() throws InterruptedException {
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();
        SmsProperties sms = smsProps(Duration.ofSeconds(2), Duration.ofMillis(120));
        TwilioCircuitBreaker breaker = newBreaker(sms, metrics);
        TwilioVerifyOtpProvider provider = newProvider(sms, breaker);

        status = 500;
        responseBody = "{\"message\":\"boom\"}";
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> provider.start(PHONE)).isInstanceOf(OtpProviderException.class);
        }

        assertThat(breaker.state()).isEqualTo(State.OPEN);
        assertThat(breaker.isCallPermitted()).isFalse();
        assertThat(metrics.find("resilience4j.circuitbreaker.state").tag("name", "twilio-verify").gauges())
                .isNotEmpty();

        Thread.sleep(200);
        assertThat(breaker.isCallPermitted()).isTrue();
        assertThat(breaker.state()).isEqualTo(State.HALF_OPEN);

        status = 201;
        responseBody = "{\"sid\":\"VE-ok\",\"status\":\"pending\"}";
        for (int i = 0; i < 3; i++) {
            assertThat(provider.start(PHONE)).isEqualTo(new StartResult.Sent("VE-ok"));
        }
        assertThat(breaker.state()).isEqualTo(State.CLOSED);
    }

    @Test
    void tenNormalOutcomesAnd400DoNotOpenBreaker() {
        SmsProperties sms = smsProps(Duration.ofSeconds(2), Duration.ofSeconds(30));
        TwilioCircuitBreaker breaker = newBreaker(sms, new SimpleMeterRegistry());
        TwilioVerifyOtpProvider provider = newProvider(sms, breaker);

        status = 200;
        responseBody = "{\"sid\":\"VE1\",\"status\":\"pending\"}";
        for (int i = 0; i < 4; i++) {
            assertThat(provider.check(PHONE, "000000")).isEqualTo(CheckResult.WRONG);
        }
        status = 404;
        for (int i = 0; i < 3; i++) {
            assertThat(provider.check(PHONE, "000000")).isEqualTo(CheckResult.EXPIRED);
        }
        status = 429;
        responseBody = "{\"code\":60202}";
        for (int i = 0; i < 3; i++) {
            assertThat(provider.check(PHONE, "000000")).isEqualTo(CheckResult.LOCKED);
        }
        status = 400;
        responseBody = "{\"code\":60200}";
        assertThatThrownBy(() -> provider.start(PHONE)).isInstanceOf(OtpProviderException.class);

        assertThat(breaker.state()).isEqualTo(State.CLOSED);
    }

    private static Map<String, String> parseForm(String body) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String pair : body.split("&")) {
            String[] parts = pair.split("=", 2);
            map.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                    URLDecoder.decode(parts.length > 1 ? parts[1] : "", StandardCharsets.UTF_8));
        }
        return map;
    }
}
