package com.incidentanalyzer.ai;

import java.util.List;
import java.util.Map;

/** Validated, schema-conformant analysis content (from the AI service or the rule-based fallback). */
public record AnalysisResult(
        String summary,
        String severity,
        String probableRootCause,
        double confidence,
        List<String> affectedServices,
        List<Map<String, Object>> evidence,
        List<String> alternativeHypotheses,
        List<Map<String, Object>> recommendations,
        List<Map<String, Object>> sources
) {}
