package org.contractcompare.document;

import static org.assertj.core.api.Assertions.*;

import java.math.BigInteger;
import java.nio.file.*;
import java.util.List;
import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.usermodel.*;
import org.contractcompare.comparison.DiffEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.*;

class WordContentTest {
    @TempDir Path root;

    @Test
    void readsActualNumberingAndSeparatesHiddenTextAndPageFields() throws Exception {
        Path path = root.resolve("numbered.docx");
        try (var doc = new XWPFDocument()) {
            var definition = CTAbstractNum.Factory.newInstance();
            definition.setAbstractNumId(BigInteger.ZERO);
            var level = definition.addNewLvl();
            level.setIlvl(BigInteger.ZERO);
            level.addNewStart().setVal(BigInteger.valueOf(5));
            level.addNewNumFmt().setVal(STNumberFormat.DECIMAL);
            level.addNewLvlText().setVal("%1.");
            var numbering = doc.createNumbering();
            var numId = numbering.addNum(numbering.addAbstractNum(new XWPFAbstractNum(definition)));
            for (String text : List.of("甲方不得转让。", "期限30日。")) {
                var p = doc.createParagraph();
                p.setNumID(numId);
                p.setNumILvl(BigInteger.ZERO);
                p.createRun().setText(text);
            }
            var hidden = doc.getParagraphs().getFirst().createRun();
            hidden.setText("隐藏条款");
            hidden.getCTR().addNewRPr().addNewVanish();
            var footer = doc.createFooter(HeaderFooterType.DEFAULT).createParagraph();
            var field = footer.getCTP().addNewFldSimple();
            field.setInstr("PAGE");
            field.addNewR().addNewT().setStringValue("7");
            try (var output = Files.newOutputStream(path)) {
                doc.write(output);
            }
        }
        var extracted = new Extractor(500000).extract(path, "docx");
        assertThat(extracted.text()).contains("5.甲方不得转让。", "6.期限30日。", "隐藏条款", "7");
        var result =
                new DiffEngine()
                        .compare(
                                extracted,
                                new Extractor.Document("5.甲方不得\n转让。6.期限30日。", "pdf", List.of()),
                                "CONTENT");
        assertThat(result.summary().total()).isZero();
        assertThat(result.layoutItems())
                .extracting(i -> i.source().method())
                .containsExactlyInAnyOrder("HIDDEN_TEXT", "PAGE_NUMBER");
    }

    @Test
    void pdfPageNumberDetectionDoesNotDiscardBodyAmounts() throws Exception {
        Path path = root.resolve("numbered.pdf");
        try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument()) {
            for (int i = 1; i <= 3; i++) {
                var page = new org.apache.pdfbox.pdmodel.PDPage();
                pdf.addPage(page);
                try (var stream = new org.apache.pdfbox.pdmodel.PDPageContentStream(pdf, page)) {
                    stream.beginText();
                    stream.setFont(
                            new org.apache.pdfbox.pdmodel.font.PDType1Font(
                                    org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName
                                            .HELVETICA),
                            12);
                    stream.newLineAtOffset(50, 600);
                    stream.showText("Amount");
                    stream.newLineAtOffset(0, -20);
                    stream.showText(Integer.toString(i));
                    stream.newLineAtOffset(200, -550);
                    stream.showText(Integer.toString(i));
                    stream.endText();
                }
            }
            pdf.save(path.toFile());
        }
        var extracted = new Extractor(500000).extract(path, "pdf");
        assertThat(extracted.sources().stream().filter(s -> s.method().equals("PAGE_NUMBER")))
                .hasSize(3);
        var result =
                new DiffEngine()
                        .compare(
                                extracted,
                                new Extractor.Document(
                                        "Amount 1 Amount 2 Amount 3", "txt", List.of()),
                                "CONTENT");
        assertThat(result.summary().total()).isZero();
        assertThat(result.layoutItems()).hasSize(3);
    }

    @Test
    void ignoresWordHeadersFootersAndFootnotesOnlyWhenExplicitlyEnabled() throws Exception {
        Path aPath = root.resolve("a.docx");
        Path bPath = root.resolve("b.docx");
        writeDocxWithHeaderFooterAndFootnote(aPath, "旧版页眉", "旧版页脚", "旧版脚注说明", "合同正文金额100元。");
        writeDocxWithHeaderFooterAndFootnote(bPath, "新版页眉", "新版页脚", "新版脚注说明", "合同正文金额100元。");

        var extractor = new Extractor(500000);
        var engine = new DiffEngine();

        // Default: headers, footers, and footnotes are all compared.
        var defaultRes =
                engine.compare(
                        extractor.extract(aPath, "docx"),
                        extractor.extract(bPath, "docx"),
                        "CONTENT");
        assertThat(defaultRes.summary().total()).isPositive();

        // Ignore headers/footers only: footnotes still trigger diff.
        var hfOnly = new org.contractcompare.comparison.CompareOptions(
                true, false, false, false, false, List.of());
        var hfRes =
                engine.compare(
                        extractor.extract(aPath, "docx", "AUTO", "UTF-8", hfOnly),
                        extractor.extract(bPath, "docx", "AUTO", "UTF-8", hfOnly),
                        "CONTENT",
                        hfOnly);
        assertThat(hfRes.summary().total()).isPositive();
        assertThat(hfRes.layoutItems())
                .filteredOn(i -> i.source().method().equals("HEADER_FOOTER"))
                .extracting(DiffEngine.LayoutItem::text)
                .contains("旧版页眉", "旧版页脚", "新版页眉", "新版页脚");

        // Ignore both headers/footers and footnotes: 0 body diffs in CONTENT and STRICT modes.
        var both = new org.contractcompare.comparison.CompareOptions(
                true, true, false, false, false, List.of());
        var docA = extractor.extract(aPath, "docx", "AUTO", "UTF-8", both);
        var docB = extractor.extract(bPath, "docx", "AUTO", "UTF-8", both);
        var contentRes = engine.compare(docA, docB, "CONTENT", both);
        var strictRes = engine.compare(docA, docB, "STRICT", both);
        assertThat(contentRes.summary().total()).isZero();
        assertThat(strictRes.summary().total()).isZero();
        assertThat(contentRes.layoutItems())
                .extracting(i -> i.source().method())
                .contains("HEADER_FOOTER", "FOOTNOTE_ENDNOTE");
        assertThat(strictRes.layoutItems())
                .extracting(i -> i.source().method())
                .contains("HEADER_FOOTER", "FOOTNOTE_ENDNOTE");
    }

    @Test
    void ignoresRepeatedPdfHeadersFootersWithoutDroppingSinglePageBodyText() throws Exception {
        Path aPath = root.resolve("pdf-a.pdf");
        Path bPath = root.resolve("pdf-b.pdf");
        writeMultiPagePdf(aPath, "ACME DRAFT HEADER", "Page ", "Body Clause ");
        writeMultiPagePdf(bPath, "FINAL APPROVED HEADER", "Page ", "Body Clause ");

        var extractor = new Extractor(500000);
        var engine = new DiffEngine();

        var defaultRes =
                engine.compare(
                        extractor.extract(aPath, "pdf"),
                        extractor.extract(bPath, "pdf"),
                        "CONTENT");
        assertThat(defaultRes.summary().total()).isPositive();

        var hfOpts = new org.contractcompare.comparison.CompareOptions(
                true, false, false, false, false, List.of());
        var docA = extractor.extract(aPath, "pdf", "AUTO", "UTF-8", hfOpts);
        var docB = extractor.extract(bPath, "pdf", "AUTO", "UTF-8", hfOpts);
        var contentRes = engine.compare(docA, docB, "CONTENT", hfOpts);
        assertThat(contentRes.summary().total()).isZero();
        assertThat(contentRes.layoutItems())
                .filteredOn(i -> i.source().method().equals("HEADER_FOOTER"))
                .hasSize(12);
    }

    private void writeDocxWithHeaderFooterAndFootnote(
            Path path, String headerText, String footerText, String footnoteText, String bodyText)
            throws Exception {
        try (var doc = new XWPFDocument()) {
            doc.createHeader(HeaderFooterType.DEFAULT).createParagraph().createRun().setText(headerText);
            doc.createParagraph().createRun().setText(bodyText);
            doc.createFooter(HeaderFooterType.DEFAULT).createParagraph().createRun().setText(footerText);
            var fn = doc.createFootnote();
            fn.createParagraph().createRun().setText(footnoteText);
            try (var output = Files.newOutputStream(path)) {
                doc.write(output);
            }
        }
    }

    private void writeMultiPagePdf(Path path, String header, String footerPrefix, String bodyPrefix)
            throws Exception {
        try (var pdf = new org.apache.pdfbox.pdmodel.PDDocument()) {
            for (int i = 1; i <= 3; i++) {
                var page = new org.apache.pdfbox.pdmodel.PDPage();
                pdf.addPage(page);
                try (var stream = new org.apache.pdfbox.pdmodel.PDPageContentStream(pdf, page)) {
                    var font =
                            new org.apache.pdfbox.pdmodel.font.PDType1Font(
                                    org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName
                                            .HELVETICA);
                    stream.beginText();
                    stream.setFont(font, 10);
                    // Top header (near y=760 on 792pt page -> normalized y ~ 0.04)
                    stream.newLineAtOffset(50, 760);
                    stream.showText(header);
                    stream.endText();

                    stream.beginText();
                    stream.setFont(font, 12);
                    // Body text in middle
                    stream.newLineAtOffset(50, 500);
                    stream.showText(bodyPrefix + i);
                    stream.endText();

                    stream.beginText();
                    stream.setFont(font, 10);
                    // Bottom footer (near y=30 on 792pt page -> normalized y ~ 0.96)
                    stream.newLineAtOffset(50, 30);
                    stream.showText(footerPrefix + i + " of 3");
                    stream.endText();
                }
            }
            pdf.save(path.toFile());
        }
    }
}
