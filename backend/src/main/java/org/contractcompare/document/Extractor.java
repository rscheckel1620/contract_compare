package org.contractcompare.document;

import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.xwpf.usermodel.*;
import org.contractcompare.common.AppException;
import org.contractcompare.comparison.CompareOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.w3c.dom.Node;

@Component
public class Extractor {
    public static final double LOW_CONFIDENCE_THRESHOLD = 0.90;
    private static final int PDF_OCR_DPI = 300;

    public record Source(
            int page,
            String location,
            String method,
            Double confidence,
            List<List<Double>> polygon) {}

    public record Document(
            String text,
            String format,
            List<String> warnings,
            List<Source> sources,
            String parserVersion,
            long ocrMillis,
            Map<String, String> modelHashes) {
        public Document(String text, String format, List<String> warnings) {
            this(text, format, warnings, List.of(), "text-v1", 0, Map.of());
        }
    }

    private static class OcrMetrics {
        long millis;
        String model;
        final Map<String, String> hashes = new TreeMap<>();
    }

    private record PageMarker(int line, int page, int value, double y) {}

    private record MarginCandidate(
            int line,
            int page,
            String band,
            double minY,
            String signature,
            boolean ocr,
            boolean standalonePageLabel) {}

    private static final Pattern STANDALONE_PAGE_LABEL =
            Pattern.compile(
                    "^(?:第\\s*\\d{1,4}\\s*页(?:\\s*[/／,，]?\\s*共?\\s*\\d{1,4}\\s*页?)?"
                            + "|[-—–·\\s]*\\d{1,4}\\s*[/／]\\s*\\d{1,4}\\s*[-—–·\\s]*"
                            + "|[-—–·]+\\s*\\d{1,4}\\s*[-—–·]+"
                            + "|(?i)page\\s*\\d{1,4}(?:\\s*(?:of|/)\\s*\\d{1,4})?)$");

    private final int maxCharacters;
    private OcrClient ocr;
    private OfficeClient office;

    @Autowired
    public void setOffice(OfficeClient office) {
        this.office = office;
    }

    @Autowired
    public void setOcr(OcrClient ocr) {
        this.ocr = ocr;
    }

    public Extractor(@Value("${app.max-characters:500000}") int maxCharacters) {
        this.maxCharacters = maxCharacters;
        ZipSecureFile.setMinInflateRatio(0.01);
        ZipSecureFile.setMaxEntrySize(32L * 1024 * 1024);
        ZipSecureFile.setMaxTextSize(4L * 1024 * 1024);
    }

    public Document extract(Path file, String format) {
        return extract(file, format, "AUTO");
    }

    public Document extract(Path file, String format, String mode) {
        return extract(file, format, mode, "UTF-8");
    }

    public Document extract(Path file, String format, String mode, String encoding) {
        return extract(file, format, mode, encoding, CompareOptions.DEFAULTS);
    }

    public Document extract(
            Path file, String format, String mode, String encoding, CompareOptions options) {
        CompareOptions opts = options == null ? CompareOptions.DEFAULTS : options;
        if (!Set.of("UTF-8", "UTF-16", "UTF-16LE", "UTF-16BE", "GB18030").contains(encoding))
            throw new AppException(400, "INVALID_ENCODING_OPTION", "不支持的 TXT 编码选项");
        try {
            var warnings = new ArrayList<String>();
            var lines = new ArrayList<String>();
            var sources = new ArrayList<Source>();
            var metrics = new OcrMetrics();
            String version = "text-v2";
            switch (format) {
                case "txt" -> {
                    version = "text-v3/" + encoding;
                    var decoder =
                            java.nio.charset.Charset.forName(encoding)
                                    .newDecoder()
                                    .onMalformedInput(CodingErrorAction.REPORT)
                                    .onUnmappableCharacter(CodingErrorAction.REPORT);
                    String text =
                            decoder.decode(ByteBuffer.wrap(Files.readAllBytes(file))).toString();
                    if (text.startsWith("\uFEFF")) text = text.substring(1);
                    if (text.codePoints()
                            .anyMatch(
                                    c ->
                                            Character.isISOControl(c)
                                                    && c != '\n'
                                                    && c != '\r'
                                                    && c != '\t'))
                        throw new AppException(422, "INVALID_TEXT", "TXT 含有非文本控制字符，请保存为 UTF-8 后重试");
                    add(lines, sources, text, new Source(0, "行", "TEXT", null, null));
                }
                case "docx" -> {
                    version = "Apache-POI-5.5.1/XWPF/numbering-fields-v2";
                    try (var input = Files.newInputStream(file);
                            var doc = new XWPFDocument(input)) {
                        if (hasRevision(doc.getDocument().getDomNode())) revision();
                        var context = new WordContext();
                        for (var header : doc.getHeaderList())
                            addBody(lines, sources, header.getBodyElements(), "页眉", context, opts);
                        addBody(lines, sources, doc.getBodyElements(), "正文", context, opts);
                        for (var footer : doc.getFooterList())
                            addBody(lines, sources, footer.getBodyElements(), "页脚", context, opts);
                        for (var note : doc.getFootnotes())
                            addBody(
                                    lines,
                                    sources,
                                    note.getBodyElements(),
                                    "脚注 " + note.getId(),
                                    context,
                                    opts);
                        for (var note : doc.getEndnotes())
                            addBody(
                                    lines,
                                    sources,
                                    note.getBodyElements(),
                                    "尾注 " + note.getId(),
                                    context,
                                    opts);
                        for (var extra : context.extras)
                            add(lines, sources, extra.text, extra.source);
                        warnings.add(
                                "Word 已读取正文、表格、自动编号、页眉页脚及脚注文字；隐藏文字和自动页码单独列出。嵌入图片、复杂浮动对象及版式需核对原件。");
                        if (opts.ignoreHeadersFooters()) {
                            long ignored = countNonBlank(lines, sources, "HEADER_FOOTER");
                            warnings.add(
                                    ignored > 0
                                            ? "已按设置忽略 Word 页眉页脚（共 " + ignored + " 项），被忽略内容已在附加核对信息中单独列出。"
                                            : "已开启忽略页眉页脚，但该 Word 文档未检测到非空页眉或页脚。");
                        }
                        if (opts.ignoreFootnotes()) {
                            long ignored = countNonBlank(lines, sources, "FOOTNOTE_ENDNOTE");
                            warnings.add(
                                    ignored > 0
                                            ? "已按设置忽略 Word 脚注/尾注（共 " + ignored + " 项），被忽略内容已在附加核对信息中单独列出。"
                                            : "已开启忽略脚注/尾注，但该 Word 文档未检测到脚注或尾注。");
                        }
                    }
                }
                case "doc" -> {
                    version = "Apache-POI-5.5.1/HWPF";
                    try (var input = Files.newInputStream(file);
                            var doc = new HWPFDocument(input);
                            var extractor = new WordExtractor(doc)) {
                        var range = doc.getOverallRange();
                        for (int i = 0; i < range.numCharacterRuns(); i++) {
                            var run = range.getCharacterRun(i);
                            if (run.isMarkedDeleted() || run.isMarkedInserted()) revision();
                        }
                        if (office != null) {
                            Path normalized = office.normalize(file);
                            try {
                                var converted = extract(normalized, "docx", mode, encoding, opts);
                                var notes = new ArrayList<>(converted.warnings());
                                notes.add("旧版 DOC 经本地 Office 兼容转换读取，自动域可能重新计算；上传原件保持不变。");
                                return new Document(
                                        converted.text(),
                                        "doc",
                                        notes,
                                        converted.sources(),
                                        "office-normalize-v1/gotenberg-8.38.1/"
                                                + converted.parserVersion(),
                                        converted.ocrMillis(),
                                        converted.modelHashes());
                            } finally {
                                Files.deleteIfExists(normalized);
                            }
                        }
                        add(
                                lines,
                                sources,
                                extractor.getText().replace('\u0007', '\t'),
                                new Source(0, "Word 文字流", "TEXT", null, null));
                        warnings.add("旧版 DOC 使用兼容解析：正文、基础表格及页眉页脚文字纳入；自动编号、文本框、批注、嵌入图片和排版需核对原件。");
                    }
                }
                case "pdf" -> {
                    version =
                            "Apache-PDFBox-3.0.8/geometry-v1/PP-OCRv6-small/render300dpi/orientation-v1/det1600max-rec6-cpu-thread-v4";
                    try (var pdf = Loader.loadPDF(file.toFile())) {
                        if (pdf.isEncrypted())
                            throw new AppException(422, "ENCRYPTED_DOCUMENT", "不支持加密 PDF，请解密后重试");
                        if (!pdf.getCurrentAccessPermission().canExtractContent())
                            throw new AppException(
                                    422, "PDF_EXTRACTION_DENIED", "PDF 不允许提取文字，请提供已获授权的可处理文件");
                        if (pdf.getNumberOfPages() > 200)
                            throw new AppException(413, "PAGE_LIMIT", "PDF 超过 200 页，未进行截断处理");
                        var renderer = new PDFRenderer(pdf);
                        int ocrPages = 0;
                        var markers = new ArrayList<PageMarker>();
                        for (int page = 1; page <= pdf.getNumberOfPages(); page++) {
                            if (Thread.currentThread().isInterrupted())
                                throw new InterruptedException();
                            var stripper = new PositionedPdfText(page);
                            String text = stripper.getText(pdf).stripTrailing();
                            boolean recognize =
                                    mode.equals("OCR")
                                            || text.isBlank()
                                            || hasBrokenTextLayer(text)
                                            || ImageDetector.containsImages(pdf.getPage(page - 1));
                            if (recognize) {
                                if (++ocrPages > 100)
                                    throw new AppException(
                                            413, "OCR_PAGE_LIMIT", "需要 OCR 的页面超过 100 页，请拆分文件");
                                var box = pdf.getPage(page - 1).getCropBox();
                                if (box.getWidth()
                                                * box.getHeight()
                                                * Math.pow(PDF_OCR_DPI / 72.0, 2)
                                        > 40_000_000)
                                    throw new AppException(
                                            413, "PIXEL_LIMIT", "PDF 页面渲染超过 4000 万像素");
                                Path image =
                                        Files.createTempFile(file.getParent(), "page-", ".png");
                                try {
                                    var rendered =
                                            renderer.renderImageWithDPI(page - 1, PDF_OCR_DPI);
                                    if (isPureWhite(rendered))
                                        warnings.add(
                                                "PDF 第 "
                                                        + page
                                                        + " 页在 300 dpi 渲染后所有像素均为纯白，作为空白页跳过；请核对原件。");
                                    else {
                                        ImageIO.write(rendered, "png", image.toFile());
                                        recognize(image, page, lines, sources, warnings, metrics);
                                    }
                                } finally {
                                    Files.deleteIfExists(image);
                                }
                            } else {
                                var box = pdf.getPage(page - 1).getCropBox();
                                for (var line : stripper.lines()) {
                                    double x = line.x() / box.getWidth(),
                                            y = line.y() / box.getHeight();
                                    double right = line.right() / box.getWidth(),
                                            bottom = line.bottom() / box.getHeight();
                                    if (line.text().strip().matches("[0-9]{1,4}")
                                            && (y > .88 || bottom < .08))
                                        markers.add(
                                                new PageMarker(
                                                        lines.size(),
                                                        page,
                                                        Integer.parseInt(line.text().strip()),
                                                        y));
                                    add(
                                            lines,
                                            sources,
                                            line.text(),
                                            new Source(
                                                    page,
                                                    "PDF 第 " + page + " 页",
                                                    "TEXT",
                                                    null,
                                                    List.of(
                                                            List.of(x, y), List.of(right, y),
                                                            List.of(right, bottom),
                                                                    List.of(x, bottom))));
                                }
                            }
                        }
                        for (var marker : markers) {
                            // Require a running sequence on at least three adjacent pages,
                            // at the same margin position. Never drop arbitrary numeric lines.
                            var run =
                                    markers.stream()
                                            .filter(
                                                    m ->
                                                            m.page - m.value
                                                                            == marker.page
                                                                                    - marker.value
                                                                    && Math.abs(m.y - marker.y)
                                                                            < .02)
                                            .sorted(Comparator.comparingInt(PageMarker::page))
                                            .toList();
                            boolean confirmed = false;
                            for (int i = 0; i + 2 < run.size(); i++)
                                if (run.get(i + 1).page == run.get(i).page + 1
                                        && run.get(i + 2).page == run.get(i).page + 2
                                        && run.stream().anyMatch(m -> m.line == marker.line))
                                    confirmed = true;
                            if (confirmed) {
                                var old = sources.get(marker.line);
                                sources.set(
                                        marker.line,
                                        new Source(
                                                old.page(),
                                                "PDF 第 " + old.page() + " 页 / 连续页码",
                                                "PAGE_NUMBER",
                                                null,
                                                old.polygon()));
                            }
                        }
                        if (opts.ignoreHeadersFooters()) {
                            int ignored = markPdfHeadersFooters(lines, sources);
                            warnings.add(
                                    ignored > 0
                                            ? "已按设置忽略 PDF 页眉页脚（按页边位置及跨页重复规则识别出 "
                                                    + ignored
                                                    + " 项），被忽略内容已在附加核对信息中单独列出。"
                                            : "已开启忽略页眉页脚，但该 PDF 未检测到符合跨页重复/页码样式的页眉页脚（为避免误删正文，单页或非重复页边内容保持参与比对）。");
                        }
                        if (ocrPages > 0) {
                            if (metrics.model != null && !metrics.model.isBlank())
                                version =
                                        "Apache-PDFBox-3.0.8/geometry-v1/render300dpi/"
                                                + metrics.model;
                            warnings.add("扫描或含图页面整页 OCR，避免与文本层重复计入；识别文字需核对原页，印章和签名不属于文字一致性结论。");
                        }
                        warnings.add("PDF 按页面阅读顺序提取；复杂多栏、表格和断行请核对原件。数字文本位置定位到页。");
                    }
                }
                case "png", "jpg", "jpeg" -> {
                    version =
                            "PaddleOCR-3.8.0/PP-OCRv6-small/cpu/orientation-v1/det1600max-rec6-thread-v4";
                    recognize(file, 1, lines, sources, warnings, metrics);
                    if (metrics.model != null && !metrics.model.isBlank())
                        version = "PaddleOCR-3.8.0/" + metrics.model;
                    warnings.add("图片使用 OCR 识别及四方向检测，区域坐标已映射回上传原图；低分文字、倾斜照片、印章、签名和排版请核对原件。");
                }
                default ->
                        throw new AppException(
                                415, "UNSUPPORTED_FORMAT", "支持 TXT、DOCX、DOC、PDF、PNG 和 JPG");
            }
            if (!opts.ignorePatterns().isEmpty()) {
                int ignoredByRule = markWholeLineIgnoreRules(lines, sources, opts);
                if (ignoredByRule > 0)
                    warnings.add(
                            "自定义忽略规则已整行排除 "
                                    + ignoredByRule
                                    + " 项内容（已单独列于附加核对信息中，便于核查）。");
            }
            String text = String.join("\n", lines);
            if (text.isBlank())
                throw new AppException(422, "NO_COMPARABLE_TEXT", "未提取到可比对文字，请核对文件内容和格式");
            if (text.codePointCount(0, text.length()) > maxCharacters)
                throw new AppException(413, "TEXT_LIMIT", "提取文字超过 50 万字符，未进行截断比对");
            return new Document(
                    text,
                    format,
                    List.copyOf(warnings),
                    List.copyOf(sources),
                    version,
                    metrics.millis,
                    Map.copyOf(metrics.hashes));
        } catch (AppException e) {
            throw e;
        } catch (java.nio.charset.CharacterCodingException e) {
            throw new AppException(
                    422, "INVALID_ENCODING", "TXT 无法按 " + encoding + " 解码，请选择正确的文字编码或另存为 UTF-8");
        } catch (org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException e) {
            throw new AppException(422, "ENCRYPTED_DOCUMENT", "不支持加密 PDF，请解密后重试");
        } catch (Exception e) {
            throw new AppException(422, "INVALID_DOCUMENT", "文件无法解析，可能已损坏、加密或与扩展名不符");
        }
    }

    private void recognize(
            Path image,
            int page,
            List<String> lines,
            List<Source> sources,
            List<String> warnings,
            OcrMetrics metrics)
            throws Exception {
        if (ocr == null) throw new AppException(503, "OCR_UNAVAILABLE", "OCR 服务未配置");
        long begin = System.nanoTime();
        var result = ocr.recognize(image);
        metrics.millis += (System.nanoTime() - begin) / 1_000_000;
        if (result.model() != null && !result.model().isBlank()) metrics.model = result.model();
        if (result.modelHashes() != null) metrics.hashes.putAll(result.modelHashes());
        if (result.orientationConfidence() != null && result.orientationConfidence() < 0.90)
            warnings.add("第 " + page + " 页方向判断置信度不足，未自动旋转，请核对原图方向及识别文字。");
        else if (result.orientationDegrees() != 0)
            warnings.add(
                    "第 "
                            + page
                            + " 页已按方向模型逆时针旋转 "
                            + result.orientationDegrees()
                            + " 度识别；高亮区域已映射回原图，请核对识别结果。");
        // An empty OCR result is not evidence of a blank page. Never claim identical.
        if (result.blocks().isEmpty())
            throw new AppException(422, "OCR_NO_TEXT", "第 " + page + " 页未识别到文字，无法确认是空白页，请人工核对后重试");
        int low = 0;
        for (var block : result.blocks()) {
            add(
                    lines,
                    sources,
                    block.text(),
                    new Source(
                            page,
                            "第 " + page + " 页识别区域",
                            "OCR",
                            block.confidence(),
                            block.polygon()));
            if (block.confidence() < LOW_CONFIDENCE_THRESHOLD) low++;
        }
        if (low > 0)
            warnings.add("第 " + page + " 页有 " + low + " 个低置信度文字区域（低于 0.90），请核对原文；该提示与是否有差异无关。");
    }

    private record WordExtra(String text, Source source) {}

    private static class WordContext {
        final WordNumbering numbering = new WordNumbering();
        final List<WordExtra> extras = new ArrayList<>();
    }

    private void addBody(
            List<String> lines,
            List<Source> sources,
            List<IBodyElement> elements,
            String location,
            WordContext context,
            CompareOptions options) {
        boolean isHeaderFooter = location.startsWith("页眉") || location.startsWith("页脚");
        boolean isFootnote = location.startsWith("脚注") || location.startsWith("尾注");
        String method =
                (options.ignoreHeadersFooters() && isHeaderFooter)
                        ? "HEADER_FOOTER"
                        : (options.ignoreFootnotes() && isFootnote)
                                ? "FOOTNOTE_ENDNOTE"
                                : "TEXT";
        int index = 0;
        for (var e : elements) {
            String path = location + " / " + (++index);
            if (e instanceof XWPFParagraph p) {
                if (hasRevision(p.getCTP().getDomNode())) revision();
                var content = new WordParagraphText(p.getCTP().getDomNode(), isHeaderFooter);
                add(
                        lines,
                        sources,
                        context.numbering.prefix(p) + content.text,
                        new Source(0, path, method, null, null));
                for (var extra : content.extras)
                    context.extras.add(
                            new WordExtra(
                                    extra.text(),
                                    new Source(
                                            0,
                                            path
                                                    + (extra.method().equals("HIDDEN_TEXT")
                                                            ? " / 隐藏文字"
                                                            : " / 自动页码"),
                                            extra.method(),
                                            null,
                                            null)));
            } else if (e instanceof XWPFTable table) {
                if (hasRevision(table.getCTTbl().getDomNode())) revision();
                int row = 0;
                for (var r : table.getRows()) {
                    row++;
                    int cell = 0;
                    for (var c : r.getTableCells())
                        addBody(
                                lines,
                                sources,
                                c.getBodyElements(),
                                path + " / 表格行 " + row + " 列 " + (++cell),
                                context,
                                options);
                }
            }
        }
    }

    private long countNonBlank(List<String> lines, List<Source> sources, String method) {
        long count = 0;
        for (int i = 0; i < lines.size() && i < sources.size(); i++) {
            if (method.equals(sources.get(i).method()) && !lines.get(i).isBlank()) count++;
        }
        return count;
    }

    private int markPdfHeadersFooters(List<String> lines, List<Source> sources) {
        var candidates = new ArrayList<MarginCandidate>();
        for (int i = 0; i < lines.size() && i < sources.size(); i++) {
            Source s = sources.get(i);
            String line = lines.get(i);
            if (s.page() <= 0
                    || line.isBlank()
                    || (!"TEXT".equals(s.method()) && !"OCR".equals(s.method()))
                    || s.polygon() == null
                    || s.polygon().isEmpty()) continue;
            double minY = 1.0, maxY = 0.0;
            for (var pt : s.polygon()) {
                if (pt.size() < 2) continue;
                double py = pt.get(1);
                if (py < minY) minY = py;
                if (py > maxY) maxY = py;
            }
            if (minY > maxY) continue;
            String band = null;
            if (maxY <= 0.115 || (minY <= 0.085 && maxY <= 0.145)) band = "TOP";
            else if (minY >= 0.885 || (maxY >= 0.915 && minY >= 0.855)) band = "BOTTOM";
            if (band == null) continue;
            String stripped = line.strip();
            candidates.add(
                    new MarginCandidate(
                            i,
                            s.page(),
                            band,
                            minY,
                            marginSignature(stripped),
                            "OCR".equals(s.method()),
                            STANDALONE_PAGE_LABEL.matcher(stripped).matches()));
        }
        int marked = 0;
        for (MarginCandidate c : candidates) {
            boolean confirmed = c.standalonePageLabel();
            if (!confirmed && !c.signature().isEmpty()) {
                var pages = new HashSet<Integer>();
                for (MarginCandidate other : candidates) {
                    if (!other.band().equals(c.band())) continue;
                    if (Math.abs(other.minY() - c.minY()) > 0.035) continue;
                    boolean same =
                            other.signature().equals(c.signature())
                                    || ((c.ocr() || other.ocr())
                                            && c.signature().length() >= 6
                                            && other.signature().length() >= 6
                                            && Math.abs(other.minY() - c.minY()) <= 0.025
                                            && editDistanceAtMostOne(
                                                    c.signature(), other.signature()));
                    if (same) pages.add(other.page());
                }
                confirmed = pages.size() >= 2;
            }
            if (confirmed) {
                Source old = sources.get(c.line());
                String suffix = "TOP".equals(c.band()) ? " / 页眉" : " / 页脚";
                sources.set(
                        c.line(),
                        new Source(
                                old.page(),
                                old.location() + suffix,
                                "HEADER_FOOTER",
                                old.confidence(),
                                old.polygon()));
                marked++;
            }
        }
        return marked;
    }

    private static String marginSignature(String text) {
        String compact = text.replaceAll("[\\s\\u3000]+", "");
        compact = compact.replaceAll("第\\d+页", "#");
        compact = compact.replaceAll("共\\d+页", "#");
        compact = compact.replaceAll("(?i)page\\d+(?:of\\d+)?", "#");
        compact = compact.replaceAll("\\d+[/／]\\d+", "#");
        compact = compact.replaceAll("\\d+", "#");
        return compact.toLowerCase(Locale.ROOT);
    }

    private static boolean editDistanceAtMostOne(String a, String b) {
        int la = a.length(), lb = b.length();
        if (Math.abs(la - lb) > 1) return false;
        int i = 0, j = 0, diffs = 0;
        while (i < la && j < lb) {
            if (a.charAt(i) == b.charAt(j)) {
                i++;
                j++;
            } else {
                if (++diffs > 1) return false;
                if (la > lb) i++;
                else if (lb > la) j++;
                else {
                    i++;
                    j++;
                }
            }
        }
        return diffs + (la - i) + (lb - j) <= 1;
    }

    private int markWholeLineIgnoreRules(
            List<String> lines, List<Source> sources, CompareOptions options) {
        var rules = options.compileRules();
        if (rules.isEmpty()) return 0;
        int count = 0;
        for (int i = 0; i < lines.size() && i < sources.size(); i++) {
            Source s = sources.get(i);
            if (!"TEXT".equals(s.method()) && !"OCR".equals(s.method())) continue;
            if (CompareOptions.matchesWholeLine(lines.get(i), rules)) {
                sources.set(
                        i,
                        new Source(
                                s.page(),
                                s.location() + " / 规则忽略",
                                "IGNORED_RULE",
                                s.confidence(),
                                s.polygon()));
                count++;
            }
        }
        return count;
    }

    private void add(List<String> lines, List<Source> sources, String text, Source source) {
        for (String line : text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            lines.add(line);
            sources.add(source);
        }
    }

    private boolean isPureWhite(java.awt.image.BufferedImage image) {
        // Conservative independent evidence: even one non-white pixel requires OCR.
        for (int y = 0; y < image.getHeight(); y++)
            for (int x = 0; x < image.getWidth(); x++)
                if ((image.getRGB(x, y) & 0xffffff) != 0xffffff) return false;
        return true;
    }

    static boolean hasBrokenTextLayer(String text) {
        return text.codePoints()
                .anyMatch(
                        c ->
                                c == 0xfffd
                                        || Character.getType(c) == Character.PRIVATE_USE
                                        || (Character.isISOControl(c)
                                                && c != '\n'
                                                && c != '\r'
                                                && c != '\t'));
    }

    private void revision() {
        throw new AppException(422, "TRACKED_CHANGES", "文档含修订记录，请接受或拒绝修订并另存后重试");
    }

    private boolean hasRevision(Node node) {
        String name = node.getLocalName();
        if ("http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                        .equals(node.getNamespaceURI())
                && name != null
                && (List.of("ins", "del", "moveFrom", "moveTo").contains(name)
                        || name.endsWith("PrChange"))) return true;
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling())
            if (hasRevision(child)) return true;
        return false;
    }
}
