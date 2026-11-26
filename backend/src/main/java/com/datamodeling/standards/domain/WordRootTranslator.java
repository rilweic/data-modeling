package com.datamodeling.standards.domain;

import com.datamodeling.standards.domain.StandardModels.TranslationResult;
import com.datamodeling.standards.domain.StandardModels.WordRoot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Pure domain service for greedy longest-match Chinese-to-English word root translation.
 */
public class WordRootTranslator {

    public TranslationResult translate(String chinesePhrase, List<WordRoot> publishedRoots) {
        if (chinesePhrase == null || chinesePhrase.isBlank()) {
            return new TranslationResult("", List.of(), List.of());
        }
        String input = chinesePhrase.trim().replaceAll("\\s+", "");
        List<WordRoot> sorted = publishedRoots.stream()
                .filter(r -> "PUBLISHED".equals(r.status()) && r.cnName() != null && !r.cnName().isEmpty())
                .sorted(Comparator.comparingInt((WordRoot r) -> r.cnName().length()).reversed())
                .toList();

        List<WordRoot> matched = new ArrayList<>();
        List<String> unmatched = new ArrayList<>();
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
                    unmatched.add(unmatchedBuf.toString());
                    unmatchedBuf.setLength(0);
                }
                matched.add(hit);
                idx += hit.cnName().length();
            } else {
                unmatchedBuf.append(input.charAt(idx));
                idx++;
            }
        }
        if (!unmatchedBuf.isEmpty()) {
            unmatched.add(unmatchedBuf.toString());
        }

        String enName = matched.stream()
                .map(r -> r.enAbbr().toLowerCase())
                .collect(Collectors.joining("_"));

        return new TranslationResult(enName, matched, unmatched);
    }
}
