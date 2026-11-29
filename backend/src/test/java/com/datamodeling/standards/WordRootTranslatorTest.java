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
        assertThat(fullMatch.enFullName()).isEqualTo("trade_order_create_time");
        assertThat(fullMatch.unmatchedSegments()).isEmpty();
        assertThat(fullMatch.matchedRoots()).hasSize(3);

        TranslationResult partial = translator.translate("交易未知订单废弃词", roots);
        assertThat(partial.enName()).isEqualTo("trd_ord");
        assertThat(partial.unmatchedSegments()).containsExactly("未知", "废弃词");
        assertThat(partial.segments()).hasSize(4);
        assertThat(partial.segments().get(0).text()).isEqualTo("交易");
        assertThat(partial.segments().get(0).matched()).isTrue();
        assertThat(partial.segments().get(0).enAbbr()).isEqualTo("trd");
        assertThat(partial.segments().get(1).text()).isEqualTo("未知");
        assertThat(partial.segments().get(1).matched()).isFalse();
        assertThat(partial.segments().get(2).text()).isEqualTo("订单");
        assertThat(partial.segments().get(2).matched()).isTrue();
        assertThat(partial.segments().get(3).text()).isEqualTo("废弃词");
        assertThat(partial.segments().get(3).matched()).isFalse();
    }
}
