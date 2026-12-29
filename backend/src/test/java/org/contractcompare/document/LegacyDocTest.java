package org.contractcompare.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.poi.hwpf.HWPFDocument;
import org.contractcompare.comparison.DiffEngine;
import org.junit.jupiter.api.Test;

class LegacyDocTest {
    @Test
    void preservesChineseMoneyAndNegationInRealBinaryWordFiles() throws Exception {
        Path root = Path.of("target/generated-fixtures");
        Files.createDirectories(root);
        var extractor = new Extractor(500000);
        var documents = new java.util.ArrayList<Extractor.Document>();
        String[] texts = {"服务合同\r合同金额100000元\r甲方不得转让\r", "服务合同\r合同金额10000元\r甲方得转让\r"};
        for (int index = 0; index < 2; index++) {
            Path path = root.resolve("synthetic-" + index + ".doc");
            try (var input = getClass().getResourceAsStream("/empty.doc");
                    var doc = new HWPFDocument(input)) {
                doc.getRange().insertBefore(texts[index]);
                try (var out = Files.newOutputStream(path)) {
                    doc.write(out);
                }
            }
            var extracted = extractor.extract(path, "doc");
            assertThat(extracted.text()).contains("服务合同", index == 0 ? "不得" : "得");
            assertThat(extracted.warnings()).isNotEmpty();
            documents.add(extracted);
        }
        var diff = new DiffEngine().compare(documents.get(0), documents.get(1), "STRICT");
        assertThat(diff.summary().replaced()).isEqualTo(2);
        String deleted =
                diff.rows().stream()
                        .filter(r -> r.left() != null)
                        .flatMap(r -> r.left().spans().stream())
                        .filter(s -> s.kind().equals("DELETE"))
                        .map(DiffEngine.Span::text)
                        .collect(java.util.stream.Collectors.joining());
        assertThat(deleted).contains("0", "不");
        // Deterministic binary DOC fixtures for the external, full-stack corpus runner.
        for (int variant = 0; variant < 10; variant++) {
            for (int side = 0; side < 2; side++) {
                String content =
                        "服务合同第"
                                + variant
                                + "号\r合同金额"
                                + (side == 0 ? "73000" : "93000")
                                + "元\r履行日期2026年10月"
                                + (side == 0 ? "17" : "19")
                                + "日\r甲方"
                                + (side == 0 ? "不得" : "应当")
                                + "转让本合同\r";
                try (var input = getClass().getResourceAsStream("/empty.doc");
                        var doc = new HWPFDocument(input);
                        var out =
                                Files.newOutputStream(
                                        root.resolve("corpus-" + variant + "-" + side + ".doc"))) {
                    doc.getRange().insertBefore(content);
                    doc.write(out);
                }
            }
        }
    }
}
