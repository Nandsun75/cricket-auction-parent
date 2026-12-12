package com.cricketauction.auth.internal.otp;

import com.cricketauction.auth.internal.SmsProperties;
import com.cricketauction.common.logging.FinalLog;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Twilio Verify v2 REST adapter using Spring {@link RestClient} (ADR-0019, ADR-0020).
 * Never logs request or response bodies, phone numbers, codes or credentials.
 */
@Component
@ConditionalOnProperty(name = "app.sms.provider", havingValue = "twilio-verify", matchIfMissing = true)
public class TwilioVerifyOtpProvider implements OtpProvider {

    private static final int TWILIO_MAX_CHECK_ATTEMPTS = 60202;
    private static final int TWILIO_MAX_SEND_ATTEMPTS = 60203;

    record HealthCheckOutcome(boolean healthy, int httpStatus, long durationMs, String error) {
    }

    private final RestClient callClient;
    private final RestClient healthClient;
    private final TwilioCircuitBreaker breaker;
    private final JsonMapper jsonMapper;
    private final String verifyServiceSid;

    TwilioVerifyOtpProvider(SmsProperties sms, TwilioCircuitBreaker breaker, JsonMapper jsonMapper) {
        SmsProperties.Twilio twilio = sms.twilio();
        String baseUrl = stripTrailingSlashes(twilio.baseUrl());
        String basicAuth = "Basic " + Base64.getEncoder().encodeToString(
                (twilio.accountSid() + ":" + twilio.authToken()).getBytes(StandardCharsets.UTF_8));
        this.callClient = buildClient(baseUrl, basicAuth, twilio.callTimeout());
        this.healthClient = buildClient(baseUrl, basicAuth, twilio.healthCheckTimeout());
        this.breaker = breaker;
        this.jsonMapper = jsonMapper;
        this.verifyServiceSid = twilio.verifyServiceSid();
    }

    @Override
    public StartResult start(String phoneE164) {
        return breaker.execute(() -> doStart(phoneE164));
    }

    @Override
    public CheckResult check(String phoneE164, String code) {
        return breaker.execute(() -> doCheck(phoneE164, code));
    }

    HealthCheckOutcome checkServiceHealth() {
        long startedAt = System.nanoTime();
        try {
            int status = healthClient.get()
                    .uri("/v2/Services/{sid}", verifyServiceSid)
                    .exchange((req, res) -> {
                        res.getBody().close();
                        return res.getStatusCode().value();
                    });
            long durationMs = (System.nanoTime() - startedAt) / 1_000_000;
            return new HealthCheckOutcome(status == 200, status, durationMs, null);
        } catch (RestClientException e) {
            long durationMs = (System.nanoTime() - startedAt) / 1_000_000;
            return new HealthCheckOutcome(false, 0, durationMs, e.getClass().getSimpleName());
        }
    }

    private StartResult doStart(String phoneE164) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("To", phoneE164);
        form.add("Channel", "sms");
        form.add("Locale", "en");
        try {
            return callClient.post()
                    .uri("/v2/Services/{sid}/Verifications", verifyServiceSid)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .exchange((req, res) -> handleStartResponse(res.getStatusCode().value(), res.getBody().readAllBytes()));
        } catch (RestClientException e) {
            throw new OtpProviderException("Twilio verification start failed: " + e.getClass().getSimpleName(), e);
        }
    }

    private StartResult handleStartResponse(int status, byte[] body) {
        if (status >= 200 && status < 300) {
            JsonNode json = parseJsonRequired(body, "start");
            String sid = textOrEmpty(json, "sid");
            String verifyStatus = textOrEmpty(json, "status");
            FinalLog.event("sms", "twilio.start", "sid=" + sid + " status=" + verifyStatus);
            return new StartResult.Sent(sid);
        }
        int code = parseTwilioCode(body);
        if (status == 429 && isMaxAttemptsCode(code)) {
            FinalLog.event("sms", "twilio.start", "status=locked");
            return new StartResult.Locked();
        }
        if (status == 400) {
            throw new NonOutageOtpProviderException("Twilio rejected start (HTTP 400, code=" + code + ")", null);
        }
        throw new OtpProviderException("Twilio start failed (HTTP " + status + ", code=" + code + ")", null);
    }

    private CheckResult doCheck(String phoneE164, String code) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("To", phoneE164);
        form.add("Code", code);
        try {
            return callClient.post()
                    .uri("/v2/Services/{sid}/VerificationCheck", verifyServiceSid)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .exchange((req, res) -> handleCheckResponse(res.getStatusCode().value(), res.getBody().readAllBytes()));
        } catch (RestClientException e) {
            throw new OtpProviderException("Twilio verification check failed: " + e.getClass().getSimpleName(), e);
        }
    }

    private CheckResult handleCheckResponse(int status, byte[] body) {
        if (status >= 200 && status < 300) {
            JsonNode json = parseJsonRequired(body, "check");
            String sid = textOrEmpty(json, "sid");
            String verifyStatus = textOrEmpty(json, "status");
            FinalLog.event("sms", "twilio.check", "sid=" + sid + " status=" + verifyStatus);
            if ("approved".equalsIgnoreCase(verifyStatus)) {
                return CheckResult.APPROVED;
            }
            if ("pending".equalsIgnoreCase(verifyStatus)) {
                return CheckResult.WRONG;
            }
            if ("canceled".equalsIgnoreCase(verifyStatus) || "expired".equalsIgnoreCase(verifyStatus)) {
                return CheckResult.EXPIRED;
            }
            throw new OtpProviderException("Unexpected Twilio verification check status: " + verifyStatus, null);
        }
        if (status == 404) {
            FinalLog.event("sms", "twilio.check", "status=expired");
            return CheckResult.EXPIRED;
        }
        int code = parseTwilioCode(body);
        if (status == 429 && isMaxAttemptsCode(code)) {
            FinalLog.event("sms", "twilio.check", "status=locked");
            return CheckResult.LOCKED;
        }
        if (status == 400) {
            throw new NonOutageOtpProviderException("Twilio rejected check (HTTP 400, code=" + code + ")", null);
        }
        throw new OtpProviderException("Twilio check failed (HTTP " + status + ", code=" + code + ")", null);
    }

    private JsonNode parseJsonRequired(byte[] body, String op) {
        if (body.length == 0) {
            throw new OtpProviderException("Empty Twilio " + op + " response", null);
        }
        try {
            return jsonMapper.readTree(body);
        } catch (JacksonException e) {
            throw new OtpProviderException("Invalid JSON in Twilio " + op + " response", e);
        }
    }

    private int parseTwilioCode(byte[] body) {
        if (body.length == 0) {
            return -1;
        }
        try {
            JsonNode node = jsonMapper.readTree(body).get("code");
            return node != null && node.isIntegralNumber() ? node.asInt() : -1;
        } catch (JacksonException e) {
            return -1;
        }
    }

    private static boolean isMaxAttemptsCode(int code) {
        return code == TWILIO_MAX_CHECK_ATTEMPTS || code == TWILIO_MAX_SEND_ATTEMPTS;
    }

    private static String textOrEmpty(JsonNode json, String field) {
        JsonNode node = json.get(field);
        return node != null && !node.isNull() ? node.asString() : "";
    }

    private static RestClient buildClient(String baseUrl, String basicAuth, Duration timeout) {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, basicAuth)
                .build();
    }

    private static String stripTrailingSlashes(String url) {
        int end = url.length();
        while (end > 0 && url.charAt(end - 1) == '/') {
            end--;
        }
        return url.substring(0, end);
    }
}
