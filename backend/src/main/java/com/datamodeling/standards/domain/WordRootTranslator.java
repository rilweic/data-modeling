package com.datamodeling.standards.domain;

import com.datamodeling.standards.domain.StandardModels.TranslationResult;
import com.datamodeling.standards.domain.StandardModels.TranslationSegment;
import com.datamodeling.standards.domain.StandardModels.WordRoot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Pure domain service for greedy longest-match Chinese-to-English word root translation.
 */
public class WordRootTranslator {

    public TranslationResult translate(String chinesePhrase, List<WordRoot> publishedRoots) {
        if (chinesePhrase == null || chinesePhrase.isBlank()) {
            return new TranslationResult("", "", List.of(), List.of(), List.of());
        }
        String input = chinesePhrase.trim().replaceAll("\\s+", "");
        List<WordRoot> sorted = publishedRoots.stream()
                .filter(r -> "PUBLISHED".equals(r.status()) && r.cnName() != null && !r.cnName().isEmpty())
                .sorted(Comparator.comparingInt((WordRoot r) -> r.cnName().length()).reversed())
                .toList();

        List<WordRoot> matched = new ArrayList<>();
        List<String> unmatched = new ArrayList<>();
        List<TranslationSegment> segments = new ArrayList<>();
        StringBuilder unmatchedBuf = new StringBuilder();

        int idx = 0;
        while (idx < input.length()) {
            WordRoot hit = null;
            for (WordRoot root : sorted) {
                if (input.startsWith(root.cnName(), idx)) {
                    hit = root;
                    break;
                }
            }
            if (hit != null) {
                if (!unmatchedBuf.isEmpty()) {
                    String miss = unmatchedBuf.toString();
                    unmatched.add(miss);
                    segments.add(new TranslationSegment(miss, false, null, null, null));
                    unmatchedBuf.setLength(0);
                }
                matched.add(hit);
                String abbr = hit.enAbbr().toLowerCase(Locale.ROOT);
                String full = normalizeFullToken(hit.enFull(), abbr);
                segments.add(new TranslationSegment(hit.cnName(), true, abbr, full, hit.id()));
                idx += hit.cnName().length();
            } else {
                unmatchedBuf.append(input.charAt(idx));
                idx++;
            }
        }
        if (!unmatchedBuf.isEmpty()) {
            String miss = unmatchedBuf.toString();
            unmatched.add(miss);
            segments.add(new TranslationSegment(miss, false, null, null, null));
        }

        String enName = matched.stream()
                .map(r -> r.enAbbr().toLowerCase(Locale.ROOT))
                .collect(Collectors.joining("_"));

        String enFullName = matched.stream()
                .map(r -> normalizeFullToken(r.enFull(), r.enAbbr().toLowerCase(Locale.ROOT)))
                .collect(Collectors.joining("_"));

        return new TranslationResult(enName, enFullName, matched, unmatched, segments);
    }

    private static String normalizeFullToken(String enFull, String fallbackAbbr) {
        if (enFull == null || enFull.isBlank()) {
            return fallbackAbbr;
        }
        String normalized = enFull.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        return normalized.isEmpty() ? fallbackAbbr : normalized;
    }
}
