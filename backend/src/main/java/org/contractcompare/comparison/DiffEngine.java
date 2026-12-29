package org.contractcompare.comparison;

import com.github.difflib.DiffUtils;
import com.github.difflib.patch.AbstractDelta;
import java.util.*;
import org.contractcompare.common.AppException;
import org.contractcompare.document.Extractor.Document;
import org.springframework.stereotype.Component;

@Component
public class DiffEngine {
    public record Span(String kind, int start, int end, String text) {}

    public record SourceRange(
            int start, int end, org.contractcompare.document.Extractor.Source source) {}

    public record Side(
            Integer line,
            String text,
            List<Span> spans,
            String originalText,
            org.contractcompare.document.Extractor.Source source,
            String blockId,
            List<Integer> originalOffsets,
            List<SourceRange> sourceRanges) {
        public Side(
                Integer line,
                String text,
                List<Span> spans,
                String originalText,
                org.contractcompare.document.Extractor.Source source,
                String blockId,
                List<Integer> originalOffsets) {
            this(line, text, spans, originalText, source, blockId, originalOffsets, List.of());
        }

        public Side(Integer line, String text, List<Span> spans) {
            this(line, text, spans, text, null, null, List.of());
        }
    }

    public record Row(int id, String type, Side left, Side right) {}

    public record Summary(int inserted, int deleted, int replaced, int total) {}

    public record LayoutItem(
            String side,
            String text,
            org.contractcompare.document.Extractor.Source source,
            String reason) {}

    public record Result(
            String engineVersion,
            String mode,
            Summary summary,
            List<String> warnings,
            List<Row> rows,
            String leftParser,
            String rightParser,
            Map<String, String> leftModelHashes,
            Map<String, String> rightModelHashes,
            Double ocrConfidenceThreshold,
            List<LayoutItem> layoutItems) {
        public Result(
                String engineVersion,
                String mode,
                Summary summary,
                List<String> warnings,
                List<Row> rows,
                String leftParser,
                String rightParser,
                Map<String, String> leftModelHashes,
                Map<String, String> rightModelHashes,
                Double ocrConfidenceThreshold) {
            this(
                    engineVersion,
                    mode,
                    summary,
                    warnings,
                    rows,
                    leftParser,
                    rightParser,
                    leftModelHashes,
                    rightModelHashes,
                    ocrConfidenceThreshold,
                    List.of());
        }
    }

    public Result compare(Document left, Document right, String mode) {
        return compare(left, right, mode, CompareOptions.DEFAULTS);
    }

    public Result compare(Document left, Document right, String mode, CompareOptions options) {
        CompareOptions opts = options == null ? CompareOptions.DEFAULTS : options;
        if ("CONTENT".equals(mode)) return new ContentDiffEngine().compare(left, right, opts);
        if (!Set.of("STRICT", "IGNORE_WHITESPACE").contains(mode))
            throw new AppException(400, "INVALID_MODE", "比对模式不正确");
        var rules = opts.compileRules();
        var layout = new ArrayList<LayoutItem>();
        var aLines = prepareLines(left, mode, opts, rules, "left", layout);
        var bLines = prepareLines(right, mode, opts, rules, "right", layout);
        if (opts.hasAny() && (aLines.isEmpty() || bLines.isEmpty()))
            throw new AppException(422, "NO_COMPARABLE_TEXT", "按当前忽略选项过滤后未剩余可比对正文，请调整选项后重试");
        // Bound Myers' worst-case work. Reject instead of silently truncating content.
        if (aLines.size() > 10000 || bLines.size() > 10000)
            throw new AppException(422, "TOO_MANY_BLOCKS", "当前阶段最多处理每侧 10000 个文本块，请拆分文件");
        if ((long) aLines.size() * bLines.size() > 4_000_000
                && !keysOf(aLines).equals(keysOf(bLines)))
            throw new AppException(422, "COMPARISON_TOO_COMPLEX", "文本块数量超过当前精细比对预算，请拆分文件后重试");
        var warnings = new LinkedHashSet<String>();
        warnings.addAll(left.warnings());
        warnings.addAll(right.warnings());
        if (opts.hasAny())
            warnings.add(
                    "本次比对已启用自定义忽略选项："
                            + String.join("、", opts.activeLabels())
                            + "；被排除的结构或规则内容已在附加核对信息中单独列出。");
        if (opts.ignorePunctuation())
            warnings.add("注意：已开启“忽略标点符号”（已保留 % 及货币符号），标点变化可能影响法律条款解释，定稿前建议关闭该项复核。");
        var result = new ArrayList<Row>();
        var deltas = new ArrayList<>(DiffUtils.diff(keysOf(aLines), keysOf(bLines)).getDeltas());
        deltas.sort(Comparator.comparingInt(d -> d.getSource().getPosition()));
        int x = 0, y = 0;
        for (var delta : deltas) {
            int sx = delta.getSource().getPosition(), sy = delta.getTarget().getPosition();
            while (x < sx && y < sy) {
                result.add(row(result.size(), aLines.get(x++), bLines.get(y++), warnings));
            }
            int an = delta.getSource().size(), bn = delta.getTarget().size();
            for (int k = 0; k < Math.max(an, bn); k++) {
                PreparedLine av = k < an ? aLines.get(sx + k) : null;
                PreparedLine bv = k < bn ? bLines.get(sy + k) : null;
                result.add(row(result.size(), av, bv, warnings));
            }
            x = sx + an;
            y = sy + bn;
        }
        while (x < aLines.size() || y < bLines.size()) {
            PreparedLine av = x < aLines.size() ? aLines.get(x++) : null;
            PreparedLine bv = y < bLines.size() ? bLines.get(y++) : null;
            result.add(row(result.size(), av, bv, warnings));
        }
        int ins = 0, del = 0, rep = 0;
        for (var r : result) {
            switch (r.type()) {
                case "INSERT" -> ins++;
                case "DELETE" -> del++;
                case "REPLACE" -> rep++;
                default -> {}
            }
        }
        return new Result(
                "java-diff-utils-4.17/blocks-v2",
                mode,
                new Summary(ins, del, rep, ins + del + rep),
                List.copyOf(warnings),
                result,
                left.parserVersion(),
                right.parserVersion(),
                left.modelHashes(),
                right.modelHashes(),
                org.contractcompare.document.Extractor.LOW_CONFIDENCE_THRESHOLD,
                layout);
    }

    private record PreparedLine(
            int lineNumber,
            String displayText,
            String keyText,
            String originalText,
            List<Integer> offsets,
            org.contractcompare.document.Extractor.Source source,
            String direction) {}

    private List<String> keysOf(List<PreparedLine> list) {
        return list.stream().map(PreparedLine::keyText).toList();
    }

    private List<PreparedLine> prepareLines(
            Document doc,
            String mode,
            CompareOptions options,
            List<CompareOptions.CompiledRule> rules,
            String direction,
            List<LayoutItem> layout) {
        String[] rawLines = doc.text().split("\n", -1);
        var out = new ArrayList<PreparedLine>(rawLines.length);
        var excludedMethods = Set.of("HEADER_FOOTER", "FOOTNOTE_ENDNOTE", "IGNORED_RULE");
        for (int i = 0; i < rawLines.length; i++) {
            var src = i < doc.sources().size() ? doc.sources().get(i) : null;
            if (src != null && excludedMethods.contains(src.method())) {
                if (!rawLines[i].isBlank())
                    layout.add(
                            new LayoutItem(
                                    direction,
                                    rawLines[i],
                                    src,
                                    ContentDiffEngine.supplementReason(src.method())));
                continue;
            }
            var norm = normalize(rawLines[i], mode, options, rules, direction, src, i + 1, layout);
            out.add(
                    new PreparedLine(
                            i + 1, norm.text, norm.key, rawLines[i], norm.offsets, src, direction));
        }
        return out;
    }

    private record Normalized(String text, String key, List<Integer> offsets) {}

    private boolean whitespace(int c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private Normalized normalize(
            String text,
            String mode,
            CompareOptions options,
            List<CompareOptions.CompiledRule> rules,
            String direction,
            org.contractcompare.document.Extractor.Source src,
            int lineNumber,
            List<LayoutItem> layout) {
        int[] points = text.codePoints().toArray();
        boolean[] masked = new boolean[points.length];
        if (!rules.isEmpty() && !text.isBlank()) {
            for (var m : CompareOptions.findMatches(text, rules)) {
                for (int k = m.startCp(); k < m.endCp() && k < points.length; k++) masked[k] = true;
                var ruleSource =
                        src != null
                                ? new org.contractcompare.document.Extractor.Source(
                                        src.page(),
                                        src.location() + " / 行内规则忽略",
                                        "IGNORED_RULE",
                                        src.confidence(),
                                        src.polygon())
                                : new org.contractcompare.document.Extractor.Source(
                                        0,
                                        "第 " + lineNumber + " 行 / 行内规则忽略",
                                        "IGNORED_RULE",
                                        null,
                                        null);
                layout.add(
                        new LayoutItem(
                                direction,
                                m.matchedText(),
                                ruleSource,
                                "自定义忽略规则（" + m.rule() + "）：已按设置排除，不计入正文差异"));
            }
        }
        var out = new StringBuilder();
        var key = new StringBuilder();
        var offsets = new ArrayList<Integer>();
        boolean ignoreWs = mode.equals("IGNORE_WHITESPACE");
        int from = 0, to = points.length;
        if (ignoreWs) {
            while (from < to && (whitespace(points[from]) || masked[from])) from++;
            while (to > from && (whitespace(points[to - 1]) || masked[to - 1])) to--;
        }
        for (int i = from; i < to; i++) {
            if (masked[i] || options.isIgnorablePunctuation(points[i])) continue;
            if (ignoreWs && whitespace(points[i])) {
                offsets.add(i);
                out.append(' ');
                key.append(' ');
                while (i + 1 < to && (whitespace(points[i + 1]) || masked[i + 1])) i++;
            } else {
                offsets.add(i);
                out.appendCodePoint(points[i]);
                key.appendCodePoint(options.normalizeCodePoint(points[i]));
            }
        }
        offsets.add(to);
        return new Normalized(out.toString(), key.toString(), List.copyOf(offsets));
    }

    private Row row(int id, PreparedLine a, PreparedLine b, Set<String> warnings) {
        if (a == null) return new Row(id, "INSERT", null, whole(b, "INSERT"));
        if (b == null) return new Row(id, "DELETE", whole(a, "DELETE"), null);
        if (a.keyText.equals(b.keyText))
            return new Row(id, "EQUAL", whole(a, "EQUAL"), whole(b, "EQUAL"));
        List<Integer> ac = a.keyText.codePoints().boxed().toList();
        List<Integer> bc = b.keyText.codePoints().boxed().toList();
        List<Integer> ad = a.displayText.codePoints().boxed().toList();
        List<Integer> bd = b.displayText.codePoints().boxed().toList();
        if ((long) ac.size() * bc.size() > 4_000_000) {
            warnings.add("超长修改段落采用整段高亮，未截断文字；请核对段落内具体变化。");
            return new Row(id, "REPLACE", whole(a, "DELETE"), whole(b, "INSERT"));
        }
        List<AbstractDelta<Integer>> changes = new ArrayList<>(DiffUtils.diff(ac, bc).getDeltas());
        changes.sort(Comparator.comparingInt(d -> d.getSource().getPosition()));
        var as = new ArrayList<Span>();
        var bs = new ArrayList<Span>();
        int x = 0, y = 0;
        for (var d : changes) {
            int sx = d.getSource().getPosition(), sy = d.getTarget().getPosition();
            add(as, ad, x, sx, "EQUAL");
            add(bs, bd, y, sy, "EQUAL");
            add(as, ad, sx, sx + d.getSource().size(), "DELETE");
            add(bs, bd, sy, sy + d.getTarget().size(), "INSERT");
            x = sx + d.getSource().size();
            y = sy + d.getTarget().size();
        }
        add(as, ad, x, ad.size(), "EQUAL");
        add(bs, bd, y, bd.size(), "EQUAL");
        return new Row(id, "REPLACE", makeSide(a, as), makeSide(b, bs));
    }

    private Side whole(PreparedLine line, String kind) {
        int len = line.displayText.codePointCount(0, line.displayText.length());
        return makeSide(line, List.of(new Span(kind, 0, len, line.displayText)));
    }

    private Side makeSide(PreparedLine line, List<Span> spans) {
        return new Side(
                line.lineNumber,
                line.displayText,
                spans,
                line.originalText,
                line.source,
                line.direction + "-" + line.lineNumber,
                line.offsets);
    }

    private void add(List<Span> out, List<Integer> chars, int from, int to, String kind) {
        if (to <= from) return;
        var s = new StringBuilder();
        for (int i = from; i < to; i++) s.appendCodePoint(chars.get(i));
        out.add(new Span(kind, from, to, s.toString()));
    }
}
