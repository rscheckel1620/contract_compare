package org.contractcompare.comparison;

import static org.assertj.core.api.Assertions.*;

import java.util.*;
import org.contractcompare.document.Extractor.Document;
import org.contractcompare.document.Extractor.Source;
import org.junit.jupiter.api.Test;

class ContentDiffEngineTest {
    private DiffEngine.Result compare(String a, String b) {
        return new DiffEngine()
                .compare(
                        new Document(a, "doc", List.of()),
                        new Document(b, "pdf", List.of()),
                        "CONTENT");
    }

    private String changes(DiffEngine.Result r, boolean left) {
        return r.rows().stream()
                .map(row -> left ? row.left() : row.right())
                .filter(Objects::nonNull)
                .flatMap(s -> s.spans().stream())
                .filter(s -> !s.kind().equals("EQUAL"))
                .map(DiffEngine.Span::text)
                .collect(java.util.stream.Collectors.joining());
    }

    @Test
    void wordParagraphAndPdfReflowAreIdentical() {
        var result =
                compare(
                        "劳动合同\n甲方不得转让本合同。合同金额100000元，期限30日。",
                        "劳 动 合 同\n甲 方 不 得 转 让\n本 合 同。合 同 金 额 100000 元，期 限\n30 日。");
        assertThat(result.summary().total()).isZero();
        assertThat(result.rows().getFirst().right().originalText()).contains("\n本 合 同");
    }

    @Test
    void rejectsEmptyVisibleContentInsteadOfClaimingIdentical() {
        assertThatThrownBy(() -> compare("", "")).hasMessageContaining("可见正文");
        assertThatThrownBy(() -> compare(" \n\t", "正文")).hasMessageContaining("可见正文");
    }

    @Test
    void reflowCannotHideMoneyNegationDateOrPunctuation() {
        var result = compare("金额100000元。甲方不得转让。期限30日。", "金 额 10000 元。\n甲方得转让。期限 60 日！");
        assertThat(changes(result, true)).contains("0", "不", "3", "。");
        assertThat(changes(result, false)).contains("6", "！");
        assertThat(result.summary().total()).isGreaterThanOrEqualTo(3);
    }

    @Test
    void insertedSectionDoesNotShiftRepeatedClauses() {
        String a = "甲方应当履约。保密义务持续有效。甲方应当履约。";
        var result = compare(a, "甲方应当履约。新增通知条款。保密义务持续有效。甲方应当履约。");
        assertThat(result.summary().inserted()).isEqualTo(1);
        assertThat(changes(result, false)).isEqualTo("新增通知条款。");
        assertThat(changes(result, true)).isEmpty();
    }

    @Test
    void preservesLatinWordBoundariesCaseNumbersAndUnicode() {
        assertThat(compare("pay now", "paynow").summary().total()).isPositive();
        assertThat(compare("1 000元", "1000元").summary().total()).isPositive();
        assertThat(compare("USD", "usd").summary().total()).isPositive();
        assertThat(compare("pay\nnow", "pay now").summary().total()).isZero();
        assertThat(changes(compare("😀金额30元", "😀金额60元"), true)).isEqualTo("3");
    }

    @Test
    void sourceRangesCoverEveryPageAndPreserveOriginalText() {
        var sources =
                List.of(
                        new Source(1, "第一页", "TEXT", null, null),
                        new Source(2, "第二页", "OCR", .6, null));
        var a = new Document("甲方不得\n转让", "pdf", List.of(), sources, "test", 0, Map.of());
        var r = new DiffEngine().compare(a, a, "CONTENT");
        var side = r.rows().getFirst().left();
        assertThat(side.sourceRanges()).hasSize(2);
        assertThat(side.originalText()).isEqualTo(a.text());
        assertThat(side.sourceRanges().getLast().source().page()).isEqualTo(2);
        assertThat(side.originalOffsets()).containsExactly(0, 1, 2, 3, 5, 6, 7);
    }

    @Test
    void largeReflowedDocumentWithOneEditDoesNotHitLineProductLimit() {
        String a = "甲方不得转让，金额100000元。".repeat(12000);
        String b = a.substring(0, 100000) + "新增内容" + a.substring(100000);
        var r = compare(a, b.replace("，", "，\n"));
        assertThat(changes(r, false)).isEqualTo("新增内容");
        assertThat(changes(r, true)).isEmpty();
    }

    @Test
    void unrelatedDocumentsReturnCompleteContentWithExplicitCoarseWarning() {
        var result = compare("甲".repeat(3000), "乙".repeat(3000));
        assertThat(result.warnings()).isNotEmpty();
        assertThat(changes(result, true)).hasSize(3000);
        assertThat(changes(result, false)).hasSize(3000);
    }

    @Test
    void randomizedEditScriptsKeepEqualSubsequencesAndAllInput() {
        var random = new Random(418);
        for (int run = 0; run < 300; run++) {
            StringBuilder a = new StringBuilder(), b = new StringBuilder();
            for (int i = 0; i < 80; i++) {
                char ch = (char) ('甲' + random.nextInt(8));
                a.append(ch);
                if (random.nextInt(5) != 0) b.append(ch);
                if (random.nextInt(7) == 0) b.append("😀");
            }
            var r = compare(a.toString(), b.toString());
            String[] rebuilt = new String[2], equal = new String[2];
            for (int side = 0; side < 2; side++) {
                final boolean left = side == 0;
                rebuilt[side] =
                        r.rows().stream()
                                .map(row -> left ? row.left() : row.right())
                                .filter(Objects::nonNull)
                                .map(DiffEngine.Side::text)
                                .collect(java.util.stream.Collectors.joining());
                equal[side] =
                        r.rows().stream()
                                .map(row -> left ? row.left() : row.right())
                                .filter(Objects::nonNull)
                                .flatMap(s -> s.spans().stream())
                                .filter(s -> s.kind().equals("EQUAL"))
                                .map(DiffEngine.Span::text)
                                .collect(java.util.stream.Collectors.joining());
            }
            assertThat(rebuilt).containsExactly(a.toString(), b.toString());
            assertThat(equal[0]).isEqualTo(equal[1]);
        }
    }

    @Test
    void snapsContextBoundariesToNaturalParagraphsWithoutAlteringEdits() {
        String intro = "第一条 双方应当严格遵守本合同约定的各项义务，任何一方不得擅自违约。";
        String bodyA = "第二条 合同总金额为人民币100000元整，应在验收合格后三十日内付清全部款项，逾期按日支付违约金。";
        String bodyB = "第二条 合同总金额为人民币10000元整，应在验收合格后三十日内付清全部款项，逾期按日支付违约金。";
        String tail = "第三条 双方因履行本合同发生争议的，应当先行友好协商解决。";
        var result = compare(intro + "\n" + bodyA + "\n" + tail, intro + "\n" + bodyB + "\n" + tail);
        assertThat(result.summary().total()).isEqualTo(1);
        assertThat(changes(result, true)).isEqualTo("0");
        assertThat(changes(result, false)).isEmpty();
        var diffRow = result.rows().stream().filter(r -> !r.type().equals("EQUAL")).findFirst().orElseThrow();
        assertThat(diffRow.left().text()).startsWith("第二条");
        assertThat(diffRow.left().text()).endsWith("违约金。");
    }
}
