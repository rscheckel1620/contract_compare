package org.contractcompare.document;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.*;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExtractorTest {
    @TempDir Path root;
    private final Extractor extractor = new Extractor(500000);

    @Test
    void normalizesUtf8BomAndWindowsNewlines() throws Exception {
        Path p = root.resolve("a.txt");
        Files.writeString(p, "\uFEFF金额100元\r\n期限30日");
        assertThat(extractor.extract(p, "txt").text()).isEqualTo("金额100元\n期限30日");
    }

    @Test
    void rejectsEmptyAndInvalidEncodingRatherThanReportingEquality() throws Exception {
        Path p = root.resolve("a.txt");
        Files.write(p, new byte[] {(byte) 0xff, (byte) 0xfe, 0});
        assertThatThrownBy(() -> extractor.extract(p, "txt")).hasMessageContaining("UTF-8");
        Files.writeString(p, " \n\t");
        assertThatThrownBy(() -> extractor.extract(p, "txt")).hasMessageContaining("未提取");
    }

    @Test
    void decodesExplicitLegacyAndUnicodeEncodingsWithoutGuessing() throws Exception {
        Path p = root.resolve("encoded.txt");
        for (String encoding : java.util.List.of("UTF-16", "UTF-16LE", "UTF-16BE", "GB18030")) {
            Files.write(
                    p, "金额73000元\r\n甲方不得转让".getBytes(java.nio.charset.Charset.forName(encoding)));
            var doc = extractor.extract(p, "txt", "AUTO", encoding);
            assertThat(doc.text()).isEqualTo("金额73000元\n甲方不得转让");
            assertThat(doc.parserVersion()).endsWith(encoding);
        }
        Files.write(p, new byte[] {(byte) 0x81});
        assertThatThrownBy(() -> extractor.extract(p, "txt", "AUTO", "GB18030"))
                .hasMessageContaining("无法按 GB18030 解码");
        assertThatThrownBy(() -> extractor.extract(p, "txt", "AUTO", "unsupported"))
                .hasMessageContaining("编码选项");
    }

    @Test
    void detectsUnreadablePdfTextAndKeepsOcrWarningsIndependentOfDifferences() throws Exception {
        assertThat(Extractor.hasBrokenTextLayer("金额73000元\n2026-10-17")).isFalse();
        assertThat(Extractor.hasBrokenTextLayer("金额\uFFFD元")).isTrue();
        assertThat(Extractor.hasBrokenTextLayer("\uE001\uE002")).isTrue();
        var ocr = org.mockito.Mockito.mock(OcrClient.class);
        extractor.setOcr(ocr);
        Path image = root.resolve("synthetic.png");
        org.mockito.Mockito.when(ocr.recognize(image))
                .thenReturn(
                        new OcrClient.Result(
                                "synthetic",
                                100,
                                100,
                                java.util.List.of(
                                        new OcrClient.Block("金额73000元", 0.89, java.util.List.of())),
                                java.util.Map.of()));
        var document = extractor.extract(image, "png");
        assertThat(document.warnings()).anyMatch(warning -> warning.contains("低于 0.90"));
        assertThat(document.parserVersion()).contains("synthetic");
        var result =
                new org.contractcompare.comparison.DiffEngine()
                        .compare(document, document, "STRICT");
        assertThat(result.summary().total()).isZero();
        assertThat(result.warnings()).anyMatch(warning -> warning.contains("低于 0.90"));
        assertThat(result.ocrConfidenceThreshold()).isEqualTo(0.90);
    }

    @Test
    void readsRealDocxParagraphsAndTablesWithCoverageWarning() throws Exception {
        Path p = root.resolve("a.docx");
        try (var doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("服务合同");
            doc.createTable(1, 2).getRow(0).getCell(0).setText("100元");
            try (var out = Files.newOutputStream(p)) {
                doc.write(out);
            }
        }
        var result = extractor.extract(p, "docx");
        assertThat(result.text()).contains("服务合同", "100元");
        assertThat(result.warnings()).isNotEmpty();
    }

    @Test
    void rejectsTrackedChanges() throws Exception {
        Path p = root.resolve("a.docx");
        try (var doc = new XWPFDocument()) {
            doc.createParagraph().getCTP().addNewIns().addNewR().addNewT().setStringValue("新增修订");
            try (var out = Files.newOutputStream(p)) {
                doc.write(out);
            }
        }
        assertThatThrownBy(() -> extractor.extract(p, "docx")).hasMessageContaining("修订");
    }

    @Test
    void readsPdfAndPreservesPageLocations() throws Exception {
        Path p = root.resolve("contract.pdf");
        try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument()) {
            for (String text : java.util.List.of("Payment 100000", "No assignment")) {
                var page = new org.apache.pdfbox.pdmodel.PDPage();
                pdf.addPage(page);
                try (var stream = new org.apache.pdfbox.pdmodel.PDPageContentStream(pdf, page)) {
                    stream.beginText();
                    stream.setFont(
                            new org.apache.pdfbox.pdmodel.font.PDType1Font(
                                    org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName
                                            .HELVETICA),
                            12);
                    stream.newLineAtOffset(40, 700);
                    stream.showText(text);
                    stream.endText();
                }
            }
            pdf.save(p.toFile());
        }
        var result = extractor.extract(p, "pdf");
        assertThat(result.text()).contains("Payment 100000", "No assignment");
        assertThat(result.sources()).extracting(Extractor.Source::page).containsExactly(1, 2);
    }

    @Test
    void refusesEncryptedPdf() throws Exception {
        Path p = root.resolve("encrypted.pdf");
        try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument()) {
            pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            pdf.protect(
                    new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy(
                            "owner-secret",
                            "reader-secret",
                            new org.apache.pdfbox.pdmodel.encryption.AccessPermission()));
            pdf.save(p.toFile());
        }
        assertThatThrownBy(() -> extractor.extract(p, "pdf")).hasMessageContaining("加密");
    }

    @Test
    void permitsOneHundredOcrPagesAndRejectsTheNextWithoutTruncation() throws Exception {
        Path p = root.resolve("ocr-limit.pdf");
        try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument()) {
            for (int i = 0; i < 100; i++) {
                pdf.addPage(
                        new org.apache.pdfbox.pdmodel.PDPage(
                                new org.apache.pdfbox.pdmodel.common.PDRectangle(2, 2)));
            }
            pdf.save(p.toFile());
            // Pixel-confirmed blank pages exercise the page budget without invoking an OCR model.
            assertThatThrownBy(() -> extractor.extract(p, "pdf")).hasMessageContaining("未提取到可比对文字");
            pdf.addPage(
                    new org.apache.pdfbox.pdmodel.PDPage(
                            new org.apache.pdfbox.pdmodel.common.PDRectangle(2, 2)));
            pdf.save(p.toFile());
            assertThatThrownBy(() -> extractor.extract(p, "pdf")).hasMessageContaining("超过 100 页");
        }
    }

    @Test
    void blankPdfPageRequiresIndependentPixelEvidenceAndKeepsActualPageNumbers() throws Exception {
        Path p = root.resolve("with-blank.pdf");
        try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument()) {
            pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            var page = new org.apache.pdfbox.pdmodel.PDPage();
            pdf.addPage(page);
            try (var stream = new org.apache.pdfbox.pdmodel.PDPageContentStream(pdf, page)) {
                stream.beginText();
                stream.setFont(
                        new org.apache.pdfbox.pdmodel.font.PDType1Font(
                                org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA),
                        12);
                stream.newLineAtOffset(40, 700);
                stream.showText("Payment 100000");
                stream.endText();
            }
            pdf.save(p.toFile());
        }
        var result = extractor.extract(p, "pdf");
        assertThat(result.text()).isEqualTo("Payment 100000");
        assertThat(result.sources()).extracting(Extractor.Source::page).containsExactly(2);
        assertThat(result.warnings()).anyMatch(w -> w.contains("所有像素均为纯白"));
        try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument()) {
            pdf.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            pdf.save(p.toFile());
        }
        assertThatThrownBy(() -> extractor.extract(p, "pdf")).hasMessageContaining("未提取到可比对文字");
    }
}
