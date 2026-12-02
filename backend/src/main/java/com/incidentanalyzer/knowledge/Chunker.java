package com.incidentanalyzer.knowledge;

import java.util.ArrayList;
import java.util.List;

/**
 * Structure-aware chunking: splits on Markdown headings and blank lines, packs paragraphs up to a target size,
 * and prefixes every chunk with its section heading so a retrieved chunk is understandable on its own.
 */
public final class Chunker {

    static final int TARGET_CHARS = 900;
    static final int MAX_CHARS = 1400;

    private Chunker() {}

    public static List<String> chunk(String title, String text) {
        List<String> chunks = new ArrayList<>();
        String heading = title;
        StringBuilder current = new StringBuilder();
        for (String block : text.replace("\r\n", "\n").split("\n\\s*\n")) {
            String b = block.strip();
            if (b.isEmpty()) continue;
            if (b.startsWith("#")) {
                flush(chunks, heading, current);
                String firstLine = b.lines().findFirst().orElse(b);
                heading = title + " › " + firstLine.replaceFirst("^#+\\s*", "").strip();
                String rest = b.substring(firstLine.length()).strip();
                if (!rest.isEmpty()) current.append(rest).append("\n\n");
                continue;
            }
            if (current.length() + b.length() > TARGET_CHARS && current.length() > 0) flush(chunks, heading, current);
            if (b.length() > MAX_CHARS) {
                for (int i = 0; i < b.length(); i += TARGET_CHARS) {
                    current.append(b, i, Math.min(b.length(), i + TARGET_CHARS + 100));
                    flush(chunks, heading, current);
                }
            } else {
                current.append(b).append("\n\n");
            }
        }
        flush(chunks, heading, current);
        return chunks;
    }

    private static void flush(List<String> chunks, String heading, StringBuilder current) {
        String body = current.toString().strip();
        if (!body.isEmpty()) chunks.add("[" + heading + "]\n" + body);
        current.setLength(0);
    }
}
