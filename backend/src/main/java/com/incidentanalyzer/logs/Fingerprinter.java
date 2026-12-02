package com.incidentanalyzer.logs;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Produces a stable fingerprint for "the same error" by stripping variable parts (ids, numbers, timings,
 * quoted values) from the message and combining it with the service and exception type.
 */
public final class Fingerprinter {

    private record Sub(Pattern p, String r) {}

    private static final List<Sub> SUBS = List.of(
            new Sub(Pattern.compile("\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b"), "<uuid>"),
            new Sub(Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d+)?\\b"), "<ip>"),
            new Sub(Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}:\\d{2}(?:[.,]\\d+)?(?:Z|[+-]\\d{2}:?\\d{2})?\\b"), "<ts>"),
            new Sub(Pattern.compile("\\b0x[0-9a-fA-F]+\\b|\\b[0-9a-fA-F]{12,}\\b"), "<hex>"),
            new Sub(Pattern.compile("\"[^\"]{0,200}\"|'[^']{0,200}'"), "<str>"),
            new Sub(Pattern.compile("(?<=[=:/#])[A-Za-z0-9_-]*\\d[A-Za-z0-9_-]*"), "<id>"),
            new Sub(Pattern.compile("\\b\\d+(?:\\.\\d+)?(?:ms|s|m|h|kb|mb|gb|%)?\\b", Pattern.CASE_INSENSITIVE), "<n>"),
            new Sub(Pattern.compile("\\s+"), " ")
    );

    private Fingerprinter() {}

    public static String template(String message) {
        String t = message == null ? "" : message;
        int nl = t.indexOf('\n');
        if (nl > 0) t = t.substring(0, nl);
        if (t.length() > 500) t = t.substring(0, 500);
        for (Sub s : SUBS) t = s.p().matcher(t).replaceAll(s.r());
        return t.trim().toLowerCase(Locale.ROOT);
    }

    public static String fingerprint(String service, String exceptionType, String message) {
        String basis = service + '|' + (exceptionType == null ? "" : exceptionType) + '|' + template(message);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(basis.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
