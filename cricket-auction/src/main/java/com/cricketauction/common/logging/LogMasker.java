package com.cricketauction.common.logging;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Masks sensitive values (passwords, tokens, phone numbers) in text written to logs. */
public final class LogMasker {

    static final String MASK = "****";

    private static final Pattern SENSITIVE_JSON_FIELD = Pattern.compile(
            "(\"(?:password|passwd|secret|token|accessToken|refreshToken|authorization|apiKey|phone|phoneNumber|ownerPhone|mobile|code)\"\\s*:\\s*)(\"(?:[^\"\\\\]|\\\\.)*\"|[^,}\\]\\s]+)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern SENSITIVE_QUERY_PARAM = Pattern.compile(
            "((?:^|[?&])(?:password|token|access_token|apiKey|phone|phoneNumber)=)[^&]*",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern BEARER = Pattern.compile("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{16,}");

    /** 10 to 15 digits, optionally with a leading + and spaces or dashes between groups. */
    private static final Pattern PHONE = Pattern.compile("\\+?\\d[\\d -]{8,16}\\d");

    /** challengeId and requestId are UUIDs and must survive every masker unchanged (DEF-5). */
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private LogMasker() {
    }

    public static String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        List<String> uuids = new ArrayList<>();
        Matcher uuidMatcher = UUID.matcher(text);
        StringBuilder shielded = new StringBuilder();
        while (uuidMatcher.find()) {
            uuids.add(uuidMatcher.group());
            uuidMatcher.appendReplacement(shielded,
                    Matcher.quoteReplacement("" + (uuids.size() - 1) + ""));
        }
        uuidMatcher.appendTail(shielded);

        String masked = SENSITIVE_JSON_FIELD.matcher(shielded).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + "\"" + MASK + "\""));
        masked = SENSITIVE_QUERY_PARAM.matcher(masked).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + MASK));
        masked = BEARER.matcher(masked).replaceAll(m -> Matcher.quoteReplacement(m.group(1) + MASK));
        masked = PHONE.matcher(masked).replaceAll(m -> digitCount(m.group()) >= 10 ? MASK : Matcher.quoteReplacement(m.group()));

        for (int i = 0; i < uuids.size(); i++) {
            masked = masked.replace("" + i + "", uuids.get(i));
        }
        return masked;
    }

    public static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, maxChars) + "...(truncated, " + text.length() + " chars)";
    }

    private static int digitCount(String s) {
        int count = 0;
        for (int i = 0; i < s.length(); i++) {
            if (Character.isDigit(s.charAt(i))) {
                count++;
            }
        }
        return count;
    }
}
