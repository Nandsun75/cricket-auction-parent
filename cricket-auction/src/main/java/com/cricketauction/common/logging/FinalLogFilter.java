package com.cricketauction.common.logging;

import jakarta.servlet.AsyncContext;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingRequestWrapper;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Writes exactly one {@code final_log} event per API request, with timings, the caller, masked request
 * and response summaries, the lifecycle events collected in {@link RequestLogContext}, and the error if
 * the request failed. Also sets and returns the {@code X-Request-Id} header.
 */
public class FinalLogFilter extends OncePerRequestFilter {

    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String LOGGER_NAME = "final_log";

    private static final Logger FINAL_LOG = LoggerFactory.getLogger(LOGGER_NAME);
    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern SSE_LIVE_PATH = Pattern.compile("^/api/v1/auctions/[^/]+/live/?$");
    private static final int BODY_CACHE_LIMIT = 16 * 1024;

    private final int maxBodyChars;

    private record RequestSummary(
            String method,
            String path,
            String query,
            String clientIp,
            String contentType) {
    }

    public FinalLogFilter(int maxBodyChars) {
        this.maxBodyChars = maxBodyChars;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = resolveRequestId(request.getHeader(REQUEST_ID_HEADER));
        RequestLogContext context = new RequestLogContext(requestId);
        ContentCachingRequestWrapper req = new ContentCachingRequestWrapper(request, BODY_CACHE_LIMIT);
        boolean sseLive = isSseLiveRequest(request);
        ContentCachingResponseWrapper cachedRes = sseLive ? null : new ContentCachingResponseWrapper(response);
        HttpServletResponse targetRes = sseLive ? response : cachedRes;
        targetRes.setHeader(REQUEST_ID_HEADER, requestId);

        RequestSummary summary = new RequestSummary(
                req.getMethod(),
                req.getRequestURI(),
                LogMasker.mask(req.getQueryString()),
                req.getRemoteAddr(),
                req.getContentType());

        MDC.put("requestId", requestId);
        FinalLog.bind(context);
        Throwable failure = null;
        try {
            chain.doFilter(req, targetRes);
        } catch (IOException | ServletException | RuntimeException e) {
            failure = e;
            if (!context.hasError()) {
                context.setError(e, "UNHANDLED");
            }
            throw e;
        } finally {
            try {
                if (sseLive) {
                    finishSseLogging(req, response, context, summary, failure);
                } else {
                    int status = resolveStatus(cachedRes, failure);
                    writeFinalLog(context, summary, req.getContentAsByteArray(), status,
                            cachedRes.getContentType(), cachedRes.getContentAsByteArray());
                    cachedRes.copyBodyToResponse();
                }
            } finally {
                FinalLog.clear();
                MDC.remove("requestId");
            }
        }
    }

    private void finishSseLogging(
            HttpServletRequest request,
            HttpServletResponse response,
            RequestLogContext context,
            RequestSummary summary,
            Throwable failure) {
        AtomicBoolean logged = new AtomicBoolean(false);
        if (request.isAsyncStarted()) {
            try {
                AsyncContext async = request.getAsyncContext();
                async.addListener(new AsyncListener() {
                    @Override
                    public void onComplete(AsyncEvent event) {
                        logSseOnce(logged, context, summary, suppliedResponse(event, response), failure);
                    }

                    @Override
                    public void onTimeout(AsyncEvent event) {
                        if (event.getThrowable() != null && !context.hasError()) {
                            context.setError(event.getThrowable(), "STREAM_TIMEOUT");
                        }
                        logSseOnce(logged, context, summary, suppliedResponse(event, response), event.getThrowable());
                    }

                    @Override
                    public void onError(AsyncEvent event) {
                        if (event.getThrowable() != null && !context.hasError()) {
                            context.setError(event.getThrowable(), "STREAM_ERROR");
                        }
                        logSseOnce(logged, context, summary, suppliedResponse(event, response), event.getThrowable());
                    }

                    @Override
                    public void onStartAsync(AsyncEvent event) {
                    }
                });
                return;
            } catch (IllegalStateException ignored) {
                // Async cycle already finished before listener registration; fall through to log synchronously.
            }
        }
        logSseOnce(logged, context, summary, response, failure);
    }

    private void logSseOnce(
            AtomicBoolean logged,
            RequestLogContext context,
            RequestSummary summary,
            HttpServletResponse response,
            Throwable failure) {
        if (!logged.compareAndSet(false, true)) {
            return;
        }
        String previousMdc = MDC.get("requestId");
        MDC.put("requestId", context.requestId());
        try {
            int status = resolveStatus(response, failure);
            writeFinalLog(context, summary, null, status, response.getContentType(), null);
        } finally {
            if (previousMdc != null) {
                MDC.put("requestId", previousMdc);
            } else {
                MDC.remove("requestId");
            }
        }
    }

    private static HttpServletResponse suppliedResponse(AsyncEvent event, HttpServletResponse fallback) {
        return event.getSuppliedResponse() instanceof HttpServletResponse httpRes ? httpRes : fallback;
    }

    private static int resolveStatus(HttpServletResponse response, Throwable failure) {
        return failure != null && response.getStatus() < 400 ? 500 : response.getStatus();
    }

    private static boolean isSseLiveRequest(HttpServletRequest request) {
        return "GET".equalsIgnoreCase(request.getMethod())
                && SSE_LIVE_PATH.matcher(request.getRequestURI()).matches();
    }

    private void writeFinalLog(
            RequestLogContext context,
            RequestSummary summary,
            byte[] requestBody,
            int status,
            String responseContentType,
            byte[] responseBody) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("method", summary.method());
        request.put("path", summary.path());
        request.put("query", summary.query());
        request.put("clientIp", summary.clientIp());
        request.put("contentType", summary.contentType());
        request.put("body", bodySummary(summary.contentType(), requestBody));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", status);
        response.put("contentType", responseContentType);
        response.put("body", bodySummary(responseContentType, responseBody));

        LoggingEventBuilder log = (status >= 500 ? FINAL_LOG.atError() : FINAL_LOG.atInfo())
                .addKeyValue("logType", "final_log")
                .addKeyValue("startedAt", context.startedAt().toString())
                .addKeyValue("finishedAt", Instant.now().toString())
                .addKeyValue("durationMs", context.elapsedMs())
                .addKeyValue("method", summary.method())
                .addKeyValue("path", summary.path())
                .addKeyValue("status", status)
                .addKeyValue("userId", context.userId())
                .addKeyValue("role", context.role())
                .addKeyValue("request", request)
                .addKeyValue("response", response)
                .addKeyValue("events", context.events())
                .addKeyValue("threads", context.threads());
        if (context.hasError()) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("class", context.errorClass());
            error.put("message", LogMasker.mask(context.errorMessage()));
            error.put("code", context.errorCode());
            log = log.addKeyValue("error", error);
        }
        log.log("{} {} -> {} ({} ms)", summary.method(), summary.path(), status, context.elapsedMs());
    }

    private String bodySummary(String contentType, byte[] body) {
        if (body == null || body.length == 0) {
            return null;
        }
        if (contentType == null || !(contentType.contains("json") || contentType.startsWith("text/")
                || contentType.contains("x-www-form-urlencoded"))) {
            return "<" + body.length + " bytes of " + contentType + ">";
        }
        String text = new String(body, StandardCharsets.UTF_8);
        return LogMasker.truncate(LogMasker.mask(text), maxBodyChars);
    }

    static String resolveRequestId(String header) {
        if (header != null && SAFE_REQUEST_ID.matcher(header).matches()) {
            return header;
        }
        return UUID.randomUUID().toString();
    }
}
