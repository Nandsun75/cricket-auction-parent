package com.cricketauction.common.logging;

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
    private static final int BODY_CACHE_LIMIT = 16 * 1024;

    private final int maxBodyChars;

    public FinalLogFilter(int maxBodyChars) {
        this.maxBodyChars = maxBodyChars;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = resolveRequestId(request.getHeader(REQUEST_ID_HEADER));
        RequestLogContext context = new RequestLogContext(requestId);
        ContentCachingRequestWrapper req = new ContentCachingRequestWrapper(request, BODY_CACHE_LIMIT);
        ContentCachingResponseWrapper res = new ContentCachingResponseWrapper(response);
        res.setHeader(REQUEST_ID_HEADER, requestId);

        MDC.put("requestId", requestId);
        FinalLog.bind(context);
        Throwable failure = null;
        try {
            chain.doFilter(req, res);
        } catch (IOException | ServletException | RuntimeException e) {
            failure = e;
            if (!context.hasError()) {
                context.setError(e, "UNHANDLED");
            }
            throw e;
        } finally {
            try {
                int status = failure != null && res.getStatus() < 400 ? 500 : res.getStatus();
                writeFinalLog(context, req, res, status);
                res.copyBodyToResponse();
            } finally {
                FinalLog.clear();
                MDC.remove("requestId");
            }
        }
    }

    private void writeFinalLog(RequestLogContext context, ContentCachingRequestWrapper req,
                               ContentCachingResponseWrapper res, int status) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("method", req.getMethod());
        request.put("path", req.getRequestURI());
        request.put("query", LogMasker.mask(req.getQueryString()));
        request.put("clientIp", req.getRemoteAddr());
        request.put("contentType", req.getContentType());
        request.put("body", bodySummary(req.getContentType(), req.getContentAsByteArray()));

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("status", status);
        response.put("contentType", res.getContentType());
        response.put("body", bodySummary(res.getContentType(), res.getContentAsByteArray()));

        LoggingEventBuilder log = (status >= 500 ? FINAL_LOG.atError() : FINAL_LOG.atInfo())
                .addKeyValue("logType", "final_log")
                .addKeyValue("startedAt", context.startedAt().toString())
                .addKeyValue("finishedAt", Instant.now().toString())
                .addKeyValue("durationMs", context.elapsedMs())
                .addKeyValue("method", req.getMethod())
                .addKeyValue("path", req.getRequestURI())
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
        log.log("{} {} -> {} ({} ms)", req.getMethod(), req.getRequestURI(), status, context.elapsedMs());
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
