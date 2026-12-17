package com.example.a2awecom.guard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.example.a2awecom.config.ProxyProperties;

/**
 * Decides whether a reply needs a permission check, from configured keywords and regular
 * expressions (proxy.guard.sensitive-keywords / sensitive-patterns). Empty config = nothing is
 * sensitive. Replace or extend this (e.g. read a sensitivity flag from A2A metadata) once the
 * real rules are known.
 */
public class SensitiveContentDetector {

    private final List<String> keywords;
    private final List<Pattern> patterns;

    public SensitiveContentDetector(ProxyProperties.Guard cfg) {
        this.keywords = cfg.getSensitiveKeywords().stream()
                .filter(k -> k != null && !k.isBlank()).map(k -> k.toLowerCase(Locale.ROOT)).toList();
        this.patterns = cfg.getSensitivePatterns().stream()
                .filter(p -> p != null && !p.isBlank()).map(Pattern::compile).toList();
    }

    /** Empty list = not sensitive. */
    public List<String> detect(String text) {
        List<String> tags = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return tags;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String k : keywords) {
            if (lower.contains(k)) {
                tags.add("keyword:" + k);
            }
        }
        for (int i = 0; i < patterns.size(); i++) {
            if (patterns.get(i).matcher(text).find()) {
                tags.add("pattern:" + i);
            }
        }
        return tags;
    }
}
