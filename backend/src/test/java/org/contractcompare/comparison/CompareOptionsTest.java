package org.contractcompare.comparison;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.*;
import java.util.List;
import org.contractcompare.common.AppException;
import org.contractcompare.document.Extractor;
import org.contractcompare.document.Extractor.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompareOptionsTest {
    @TempDir Path root;
    private final DiffEngine engine = new DiffEngine();

    @Test
    void ignoresFullHalfWidthWhilePreservingOriginalDisplayText() {
        var opts = new CompareOptions(false, false, true, false, false, List.of());
        var left = new Document("金额（１００）元，甲方：ＡＢＣ。", "txt", List.of());
        var right = new Document("金额(100)元,甲方:ABC.", "txt", List.of());

        assertThat(engine.compare(left, right, "CONTENT").summary().total()).isPositive();

        for (String mode : List.of("CONTENT", "STRICT", "IGNORE_WHITESPACE")) {
            var res = engine.compare(left, right, mode, opts);
            assertThat(res.summary().total()).as("mode=%s", mode).isZero();
            assertThat(res.rows().getFirst().left().text()).contains("（１００）");
            assertThat(res.rows().getFirst().right().text()).contains("(100)");
        }
    }

    @Test
    void ignoresPunctuationButStillProtectsPercentAndCurrencySymbols() {
        var opts = new CompareOptions(false, false, false, true, false, List.of());
        var a = new Document("甲方、乙方应按约定，支付违约金100,000元。", "txt", List.of());
        var b = new Document("甲方乙方应按约定支付违约金100000元", "txt", List.of());
        assertThat(engine.compare(a, b, "CONTENT", opts).summary().total()).isZero();
        assertThat(engine.compare(a, b, "STRICT", opts).summary().total()).isZero();

        // Percent and currency symbols must NEVER be silently ignored.
        var pctA = new Document("违约金为5%", "txt", List.of());
        var pctB = new Document("违约金为5", "txt", List.of());
        assertThat(engine.compare(pctA, pctB, "CONTENT", opts).summary().total()).isPositive();

        var curA = new Document("金额￥100", "txt", List.of());
        var curB = new Document("金额$100", "txt", List.of());
        assertThat(engine.compare(curA, curB, "CONTENT", opts).summary().total()).isPositive();
    }

    @Test
    void ignoresEnglishCaseOnlyWhenEnabledAndPreservesOriginalCase() {
        var opts = new CompareOptions(false, false, false, false, true, List.of());
        var left = new Document("Total USD 100 Inc.", "txt", List.of());
        var right = new Document("total usd 100 INC.", "txt", List.of());

        assertThat(engine.compare(left, right, "CONTENT").summary().total()).isPositive();
        var contentRes = engine.compare(left, right, "CONTENT", opts);
        var strictRes = engine.compare(left, right, "STRICT", opts);
        assertThat(contentRes.summary().total()).isZero();
        assertThat(strictRes.summary().total()).isZero();
        assertThat(contentRes.rows().getFirst().left().text()).isEqualTo("Total USD 100 Inc.");
        assertThat(contentRes.rows().getFirst().right().text()).isEqualTo("total usd 100 INC.");
    }

    @Test
    void customIgnoreRulesExcludeBothWholeLinesAndInlineSnippetsAndDiscloseInLayoutItems()
            throws Exception {
        Path aFile = root.resolve("a.txt");
        Path bFile = root.resolve("b.txt");
        Files.writeString(aFile, "内部机密 严禁外传\n第一条 付款期限30日 打印时间：2026-01-01\n第二条 保密义务");
        Files.writeString(bFile, "第一条 付款期限30日 打印时间：2026-05-20\n第二条 保密义务");

        var patterns = CompareOptions.parsePatterns("内部机密 严禁外传\n/打印时间[:：]\\s*\\d{4}-\\d{2}-\\d{2}/");
        var opts = new CompareOptions(false, false, false, false, false, patterns);
        var extractor = new Extractor(500000);
        var docA = extractor.extract(aFile, "txt", "AUTO", "UTF-8", opts);
        var docB = extractor.extract(bFile, "txt", "AUTO", "UTF-8", opts);

        for (String mode : List.of("CONTENT", "STRICT")) {
            var res = engine.compare(docA, docB, mode, opts);
            assertThat(res.summary().total()).as("mode=%s", mode).isZero();
            assertThat(res.layoutItems())
                    .filteredOn(i -> i.source().method().equals("IGNORED_RULE"))
                    .extracting(DiffEngine.LayoutItem::text)
                    .contains("内部机密 严禁外传", "打印时间：2026-01-01", "打印时间：2026-05-20");
        }
    }

    @Test
    void validatesCustomIgnoreRulesStrictly() {
        assertThatThrownBy(() -> CompareOptions.parsePatterns("/[unclosed/"))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("正则语法");
        assertThatThrownBy(() -> CompareOptions.parsePatterns("/.*/"))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("空内容");
        assertThatThrownBy(() -> CompareOptions.parsePatterns("a\n".repeat(25)))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("最多支持");
        assertThatThrownBy(() -> CompareOptions.parsePatterns("x".repeat(130)))
                .isInstanceOf(AppException.class)
                .hasMessageContaining("120");
    }
}
