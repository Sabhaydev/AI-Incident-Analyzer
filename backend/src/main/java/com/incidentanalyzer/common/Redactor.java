package com.incidentanalyzer.common;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Removes secrets and personal data from free text and metadata before it is persisted or sent to a model.
 * Patterns are deliberately conservative: false positives (over-redaction) are preferred over leaks.
 */
public final class Redactor {

    private record Rule(Pattern pattern, String replacement) {}

    private static final List<Rule> RULES = List.of(
            // Authorization headers / bearer tokens
            new Rule(Pattern.compile("(?i)(authorization\\s*[:=]\\s*)(bearer|basic)\\s+[A-Za-z0-9._~+/=-]+"), "$1$2 [REDACTED]"),
            new Rule(Pattern.compile("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]{8,}"), "Bearer [REDACTED]"),
            // JWTs
            new Rule(Pattern.compile("\\beyJ[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}\\.[A-Za-z0-9_-]{5,}\\b"), "[REDACTED_JWT]"),
            // key=value / "key":"value" secrets
            new Rule(Pattern.compile("(?i)([\"']?(?:password|passwd|pwd|secret|api[_-]?key|apikey|access[_-]?token|refresh[_-]?token|token|client[_-]?secret|cookie|set-cookie|session[_-]?id)[\"']?\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|[^\\s,;&}]+)"), "$1[REDACTED]"),
            // Connection strings with inline credentials
            new Rule(Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]*://)([^:/\\s@]+):([^@\\s/]+)@"), "$1$2:[REDACTED]@"),
            // Cloud / vendor keys
            new Rule(Pattern.compile("\\bAKIA[0-9A-Z]{16}\\b"), "[REDACTED_AWS_KEY]"),
            new Rule(Pattern.compile("\\bsk-[A-Za-z0-9_-]{16,}\\b"), "[REDACTED_API_KEY]"),
            new Rule(Pattern.compile("\\bgh[pousr]_[A-Za-z0-9]{20,}\\b"), "[REDACTED_GITHUB_TOKEN]"),
            new Rule(Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----"), "[REDACTED_PRIVATE_KEY]"),
            // PII
            new Rule(Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b"), "[REDACTED_EMAIL]"),
            new Rule(Pattern.compile("\\b\\d{3}-\\d{2}-\\d{4}\\b"), "[REDACTED_SSN]")
    );

    private static final Pattern CARD_CANDIDATE = Pattern.compile("\\b(?:\\d[ -]?){12,18}\\d\\b");

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password", "passwd", "pwd", "secret", "token", "apikey", "api_key", "api-key", "authorization",
            "cookie", "set-cookie", "access_token", "refresh_token", "client_secret", "session", "sessionid",
            "creditcard", "card_number", "cardnumber", "ssn");

    private Redactor() {}

    public static String redact(String text) {
        if (text == null || text.isEmpty()) return text;
        String out = text;
        for (Rule rule : RULES) {
            out = rule.pattern().matcher(out).replaceAll(rule.replacement());
        }
        return redactCards(out);
    }

    /** Redacts values whose key looks sensitive and recursively redacts string values. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> redact(Map<String, Object> metadata) {
        if (metadata == null || metadata.isEmpty()) return metadata;
        Map<String, Object> out = new LinkedHashMap<>();
        metadata.forEach((k, v) -> {
            if (isSensitiveKey(k)) {
                out.put(k, "[REDACTED]");
            } else if (v instanceof String s) {
                out.put(k, redact(s));
            } else if (v instanceof Map<?, ?> m) {
                out.put(k, redact((Map<String, Object>) m));
            } else {
                out.put(k, v);
            }
        });
        return out;
    }

    static boolean isSensitiveKey(String key) {
        String k = key.toLowerCase().replace(" ", "");
        if (SENSITIVE_KEYS.contains(k)) return true;
        return k.endsWith("password") || k.endsWith("secret") || k.endsWith("token") || k.endsWith("apikey");
    }

    private static String redactCards(String text) {
        Matcher m = CARD_CANDIDATE.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String digits = m.group().replaceAll("[ -]", "");
            boolean card = digits.length() >= 13 && digits.length() <= 19 && luhn(digits);
            m.appendReplacement(sb, card ? "[REDACTED_CARD]" : Matcher.quoteReplacement(m.group()));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static boolean luhn(String digits) {
        int sum = 0;
        boolean alt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int n = digits.charAt(i) - '0';
            if (alt) {
                n *= 2;
                if (n > 9) n -= 9;
            }
            sum += n;
            alt = !alt;
        }
        return sum % 10 == 0;
    }
}
