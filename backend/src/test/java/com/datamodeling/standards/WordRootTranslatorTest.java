package com.datamodeling.standards;

import com.datamodeling.standards.domain.StandardModels.TranslationResult;
import com.datamodeling.standards.domain.StandardModels.WordRoot;
import com.datamodeling.standards.domain.WordRootTranslator;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WordRootTranslatorTest {

    private final WordRootTranslator translator = new WordRootTranslator();

    @Test
    void translatesUsingGreedyLongestMatchAndIgnoresUnpublishedRoots() {
        List<WordRoot> roots = List.of(
                new WordRoot(1L, 1L, "交易", "trd", "trade", "PUBLISHED", null),
                new WordRoot(2L, 1L, "订单", "ord", "order", "PUBLISHED", null),
                new WordRoot(3L, 1L, "创建", "create", "create", "PUBLISHED", null),
                new WordRoot(4L, 1L, "创建时间", "create_time", "create_time", "PUBLISHED", null),
                new WordRoot(5L, 1L, "时间", "time", "time", "PUBLISHED", null),
                new WordRoot(6L, 1L, "废弃词", "dep", "deprecated", "DEPRECATED", null)
        );

        TranslationResult fullMatch = translator.translate("交易订单创建时间", roots);
        assertThat(fullMatch.enName()).isEqualTo("trd_ord_create_time");
        assertThat(fullMatch.unmatchedSegments()).isEmpty();
        assertThat(fullMatch.matchedRoots()).hasSize(3);

        TranslationResult partial = translator.translate("交易未知订单废弃词", roots);
        assertThat(partial.enName()).isEqualTo("trd_ord");
        assertThat(partial.unmatchedSegments()).containsExactly("未知", "废弃词");
    }
}
