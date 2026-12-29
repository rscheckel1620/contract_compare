package org.contractcompare.comparison;

import static org.assertj.core.api.Assertions.*;

import java.util.List;
import org.contractcompare.document.Extractor.Document;
import org.junit.jupiter.api.Test;

class DiffEngineTest {
    @org.junit.jupiter.api.Test
    void normalizedIndicesMapToOriginalUnicodeCodePoints() {
        var engine = new DiffEngine();
        var doc =
                new org.contractcompare.document.Extractor.Document(
                        "  甲\t\t😀  方 ", "txt", java.util.List.of());
        var side = engine.compare(doc, doc, "IGNORE_WHITESPACE").rows().getFirst().left();
        org.assertj.core.api.Assertions.assertThat(side.text()).isEqualTo("甲 😀 方");
        org.assertj.core.api.Assertions.assertThat(side.originalOffsets())
                .containsExactly(2, 3, 5, 6, 8, 9);
        org.assertj.core.api.Assertions.assertThat(side.originalText()).isEqualTo("  甲\t\t😀  方 ");
    }

    private final DiffEngine engine = new DiffEngine();

    private DiffEngine.Result compare(String a, String b) {
        return engine.compare(
                new Document(a, "txt", List.of()), new Document(b, "txt", List.of()), "STRICT");
    }

    @Test
    void catchesMoneyNegationAndDateChanges() {
        var result = compare("金额100000元\n不承担责任\n期限30日", "金额10000元\n承担责任\n期限60日");
        assertThat(result.summary().replaced()).isEqualTo(3);
        assertThat(
                        result.rows().get(1).left().spans().stream()
                                .filter(s -> s.kind().equals("DELETE"))
                                .map(DiffEngine.Span::text))
                .containsExactly("不");
    }

    @Test
    void insertedClauseDoesNotShiftTheRestOfTheDocument() {
        var result = compare("甲方\n第三条 保密义务\n第四条 履约", "甲方\n第二条 新增约定\n第三条 保密义务\n第四条 履约");
        assertThat(result.summary().inserted()).isEqualTo(1);
        assertThat(result.rows().getLast().type()).isEqualTo("EQUAL");
        assertThat(result.rows().get(1).left()).isNull();
    }

    @Test
    void identicalFilesAndRepeatedClausesKeepAllText() {
        String text = "共同条款\n共同条款\n金额10元\n";
        var result = compare(text, text);
        assertThat(result.summary().total()).isZero();
        assertThat(result.rows()).hasSize(4);
        assertThat(String.join("\n", result.rows().stream().map(r -> r.left().text()).toList()))
                .isEqualTo(text);
    }

    @Test
    void usesUnicodeCodePointOffsetsForEmoji() {
        var result = compare("😀金额30元", "😀金额60元");
        var changed =
                result.rows().getFirst().left().spans().stream()
                        .filter(s -> s.kind().equals("DELETE"))
                        .findFirst()
                        .orElseThrow();
        assertThat(changed.start()).isEqualTo(3);
        assertThat(changed.text()).isEqualTo("3");
    }

    @Test
    void blankOnlyModeCannotHideNegationOrCase() {
        var a = new Document("  应当   支付  \nUSD", "txt", List.of());
        var b = new Document("应当 支付\nusd", "txt", List.of());
        var result = engine.compare(a, b, "IGNORE_WHITESPACE");
        assertThat(result.summary().total()).isEqualTo(1);
        assertThat(result.rows().getFirst().type()).isEqualTo("EQUAL");
    }

    @Test
    void longChangedParagraphIsExplicitlyCoarseWithoutLosingText() {
        String a = "甲".repeat(2100), b = "乙".repeat(2100);
        var result = compare(a, b);
        assertThat(result.warnings()).isNotEmpty();
        assertThat(result.rows().getFirst().left().text()).isEqualTo(a);
        assertThat(result.rows().getFirst().right().text()).isEqualTo(b);
    }
}
