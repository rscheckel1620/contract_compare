package org.contractcompare.comparison;

import static org.contractcompare.comparison.DiffEngine.*;

import java.util.*;
import org.contractcompare.document.Extractor.Document;
import org.contractcompare.document.Extractor.Source;

/**
 * Aligns complete Unicode content streams before choosing any display boundaries. Unique text
 * anchors bound the edit search; source lines never determine matching.
 */
final class ContentDiffEngine {
    private static final int ANCHOR = 24;
    private static final int MAX_TRACE = 2_000_000;

    private record Edit(int a, int ae, int b, int be) {}

    private record Anchor(int a, int b) {}

    private record Flow(
            int[] raw,
            int[] chars,
            int[] keys,
            int[] offsets,
            int[] lines,
            Document doc,
            List<LayoutItem> inlineIgnored) {}

    private final List<Edit> edits = new ArrayList<>();
    private boolean coarse;
    private long work;

    Result compare(Document left, Document right) {
        return compare(left, right, CompareOptions.DEFAULTS);
    }

    Result compare(Document left, Document right, CompareOptions options) {
        CompareOptions opts = options == null ? CompareOptions.DEFAULTS : options;
        var rules = opts.compileRules();
        Flow a = flow(left, "left", opts, rules), b = flow(right, "right", opts, rules);
        if (a.chars.length == 0 || b.chars.length == 0)
            throw new org.contractcompare.common.AppException(
                    422, "NO_COMPARABLE_TEXT", "未提取到可见正文，无法确认内容是否一致");
        align(a.keys, 0, a.keys.length, b.keys, 0, b.keys.length, 0);
        List<Edit> merged = new ArrayList<>();
        for (Edit e : edits) {
            if (!merged.isEmpty()) {
                Edit p = merged.getLast();
                int gap = e.a - p.ae;
                if (gap <= 8 && e.b - p.be == gap && !boundary(a.chars, p.ae, e.a)) {
                    merged.set(merged.size() - 1, new Edit(p.a, e.ae, p.b, e.be));
                    continue;
                }
            }
            merged.add(e);
        }
        var rows = new ArrayList<Row>();
        int x = 0, y = 0, ins = 0, del = 0, rep = 0;
        for (int i = 0; i < merged.size(); i++) {
            Edit e = merged.get(i);
            int maxBefore = Math.min(e.a - x, e.b - y);
            int before = contextBefore(a, b, e.a, e.b, maxBefore);
            equalRows(rows, a, x, e.a - before, b, y, e.b - before);
            int nextA = i + 1 < merged.size() ? merged.get(i + 1).a : a.chars.length;
            int nextB = i + 1 < merged.size() ? merged.get(i + 1).b : b.chars.length;
            int maxAfter =
                    Math.min(nextA - e.ae, nextB - e.be) / (i + 1 < merged.size() ? 2 : 1);
            int after = contextAfter(a, b, e.ae, e.be, maxAfter);
            boolean removed =
                    edits.stream().anyMatch(p -> p.a >= e.a && p.ae <= e.ae && p.ae > p.a);
            boolean added = edits.stream().anyMatch(p -> p.b >= e.b && p.be <= e.be && p.be > p.b);
            String type = !removed ? "INSERT" : !added ? "DELETE" : "REPLACE";
            // Merged review regions retain the exact inner edit spans.
            rows.add(
                    new Row(
                            rows.size(),
                            type,
                            side(a, e.a - before, e.ae + after, true),
                            side(b, e.b - before, e.be + after, false)));
            switch (type) {
                case "INSERT" -> ins++;
                case "DELETE" -> del++;
                default -> rep++;
            }
            x = e.ae + after;
            y = e.be + after;
        }
        equalRows(rows, a, x, a.chars.length, b, y, b.chars.length);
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
        if (coarse) warnings.add("部分内容差异过大，已按完整变化区域标记；未省略文字，请展开原文核对。");
        var layout = new ArrayList<LayoutItem>();
        layoutItems(layout, left, "left");
        layout.addAll(a.inlineIgnored);
        layoutItems(layout, right, "right");
        layout.addAll(b.inlineIgnored);
        return new Result(
                "content-flow-v1/anchors24-bounded-myers",
                "CONTENT",
                new Summary(ins, del, rep, ins + del + rep),
                List.copyOf(warnings),
                rows,
                left.parserVersion(),
                right.parserVersion(),
                left.modelHashes(),
                right.modelHashes(),
                org.contractcompare.document.Extractor.LOW_CONFIDENCE_THRESHOLD,
                layout);
    }

    private void layoutItems(List<LayoutItem> out, Document doc, String side) {
        String[] lines = doc.text().split("\n", -1);
        for (int i = 0; i < lines.length && i < doc.sources().size(); i++) {
            Source source = doc.sources().get(i);
            if (!supplement(source)) continue;
            if (lines[i].isBlank()
                    && Set.of("HEADER_FOOTER", "FOOTNOTE_ENDNOTE", "IGNORED_RULE")
                            .contains(source.method())) continue;
            out.add(new LayoutItem(side, lines[i], source, supplementReason(source.method())));
        }
    }

    static String supplementReason(String method) {
        return switch (method) {
            case "HIDDEN_TEXT" -> "Word 隐藏文字：原件中存在，但通常不显示或打印，请单独核对";
            case "HEADER_FOOTER" -> "页眉页脚：已按比对选项忽略，不计入正文差异";
            case "FOOTNOTE_ENDNOTE" -> "脚注尾注：已按比对选项忽略，不计入正文差异";
            case "IGNORED_RULE" -> "自定义忽略规则：已按设置排除，不计入正文差异";
            default -> "自动页码：单独展示，不计入正文差异";
        };
    }

    private boolean supplement(Source source) {
        return Set.of(
                        "PAGE_NUMBER",
                        "HIDDEN_TEXT",
                        "HEADER_FOOTER",
                        "FOOTNOTE_ENDNOTE",
                        "IGNORED_RULE")
                .contains(source.method());
    }

    private static boolean sentenceEnd(int c) {
        return "。！？；!?;".indexOf(c) >= 0;
    }

    private boolean boundary(int[] chars, int from, int to) {
        for (int i = from; i < to; i++) if (sentenceEnd(chars[i])) return true;
        return false;
    }

    private boolean hasNewlineBefore(Flow f, int charIndex) {
        if (charIndex <= 0 || charIndex >= f.chars.length) return false;
        int prevEnd = f.offsets[charIndex - 1] + (f.chars[charIndex - 1] == ' ' ? 0 : 1);
        int curStart = f.offsets[charIndex];
        for (int i = prevEnd; i < curStart; i++) if (f.raw[i] == '\n') return true;
        return false;
    }

    private int contextBefore(Flow a, Flow b, int posA, int posB, int maxBefore) {
        int min = Math.min(12, maxBefore);
        int cap = Math.min(95, maxBefore);
        int sentenceMatch = -1;
        for (int d = min; d <= cap; d++) {
            if (hasNewlineBefore(a, posA - d) || hasNewlineBefore(b, posB - d)) return d;
            if (sentenceMatch < 0 && posA - d > 0 && sentenceEnd(a.chars[posA - d - 1]))
                sentenceMatch = d;
        }
        return sentenceMatch >= 0 ? sentenceMatch : Math.min(45, maxBefore);
    }

    private int contextAfter(Flow a, Flow b, int posA, int posB, int maxAfter) {
        int min = Math.min(12, maxAfter);
        int cap = Math.min(95, maxAfter);
        int sentenceMatch = -1;
        for (int d = min; d <= cap; d++) {
            if (hasNewlineBefore(a, posA + d) || hasNewlineBefore(b, posB + d)) return d;
            if (sentenceMatch < 0 && d > 0 && sentenceEnd(a.chars[posA + d - 1]))
                sentenceMatch = d;
        }
        return sentenceMatch >= 0 ? sentenceMatch : Math.min(45, maxAfter);
    }

    private static boolean space(int c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == 0x200b;
    }

    private static boolean word(int c) {
        // Spaces within Latin words/numbers are meaningful; CJK glyph spacing is layout.
        return Character.isLetterOrDigit(c)
                && Character.UnicodeScript.of(c) != Character.UnicodeScript.HAN
                && Character.UnicodeScript.of(c) != Character.UnicodeScript.HIRAGANA
                && Character.UnicodeScript.of(c) != Character.UnicodeScript.KATAKANA;
    }

    private Flow flow(
            Document doc,
            String side,
            CompareOptions options,
            List<CompareOptions.CompiledRule> rules) {
        int[] raw = doc.text().codePoints().toArray();
        var chars = new ArrayList<Integer>();
        var keys = new ArrayList<Integer>();
        var offsets = new ArrayList<Integer>();
        var inlineIgnored = new ArrayList<LayoutItem>();
        int[] lines = new int[raw.length + 1];
        boolean[] layout = new boolean[raw.length];
        boolean[] inlineMasked = new boolean[raw.length];
        int line = 0;
        for (int i = 0; i < raw.length; i++) {
            lines[i] = line;
            layout[i] = line < doc.sources().size() && supplement(doc.sources().get(line));
            if (raw[i] == '\n') line++;
        }
        lines[raw.length] = line;
        if (!rules.isEmpty()) {
            String[] textLines = doc.text().split("\n", -1);
            int cpOffset = 0;
            for (int lineIdx = 0; lineIdx < textLines.length; lineIdx++) {
                String lineText = textLines[lineIdx];
                int lineLen = lineText.codePointCount(0, lineText.length());
                Source src = lineIdx < doc.sources().size() ? doc.sources().get(lineIdx) : null;
                boolean alreadySupplement = src != null && supplement(src);
                if (!alreadySupplement && !lineText.isBlank()) {
                    var matches = CompareOptions.findMatches(lineText, rules);
                    for (var m : matches) {
                        for (int k = m.startCp(); k < m.endCp() && cpOffset + k < raw.length; k++)
                            inlineMasked[cpOffset + k] = true;
                        Source ruleSource =
                                src != null
                                        ? new Source(
                                                src.page(),
                                                src.location() + " / 行内规则忽略",
                                                "IGNORED_RULE",
                                                src.confidence(),
                                                src.polygon())
                                        : new Source(
                                                0,
                                                "第 " + (lineIdx + 1) + " 行 / 行内规则忽略",
                                                "IGNORED_RULE",
                                                null,
                                                null);
                        inlineIgnored.add(
                                new LayoutItem(
                                        side,
                                        m.matchedText(),
                                        ruleSource,
                                        "自定义忽略规则（" + m.rule() + "）：已按设置排除，不计入正文差异"));
                    }
                }
                cpOffset += lineLen + 1;
            }
        }
        for (int i = 0; i < raw.length; i++) {
            boolean isPunctSkip =
                    !layout[i]
                            && !inlineMasked[i]
                            && !space(raw[i])
                            && options.isIgnorablePunctuation(raw[i]);
            if (space(raw[i]) || layout[i] || inlineMasked[i] || isPunctSkip) {
                int start = i;
                boolean hadSpaceOrBreak = space(raw[i]) || layout[i];
                while (i + 1 < raw.length) {
                    int next = raw[i + 1];
                    boolean nextPunct =
                            !layout[i + 1]
                                    && !inlineMasked[i + 1]
                                    && !space(next)
                                    && options.isIgnorablePunctuation(next);
                    if (space(next) || layout[i + 1] || inlineMasked[i + 1] || nextPunct) {
                        if (space(next) || layout[i + 1]) hadSpaceOrBreak = true;
                        i++;
                    } else break;
                }
                if (hadSpaceOrBreak
                        && !chars.isEmpty()
                        && i + 1 < raw.length
                        && word(chars.getLast())
                        && word(raw[i + 1])) {
                    chars.add((int) ' ');
                    keys.add((int) ' ');
                    offsets.add(start);
                }
            } else {
                chars.add(raw[i]);
                keys.add(options.normalizeCodePoint(raw[i]));
                offsets.add(i);
            }
        }
        offsets.add(raw.length);
        return new Flow(
                raw,
                chars.stream().mapToInt(Integer::intValue).toArray(),
                keys.stream().mapToInt(Integer::intValue).toArray(),
                offsets.stream().mapToInt(Integer::intValue).toArray(),
                lines,
                doc,
                inlineIgnored);
    }

    private void align(int[] a, int fromA, int toA, int[] b, int fromB, int toB, int depth) {
        while (fromA < toA && fromB < toB && a[fromA] == b[fromB]) {
            fromA++;
            fromB++;
        }
        while (fromA < toA && fromB < toB && a[toA - 1] == b[toB - 1]) {
            toA--;
            toB--;
        }
        if (fromA == toA || fromB == toB) {
            if (fromA != toA || fromB != toB) edits.add(new Edit(fromA, toA, fromB, toB));
            return;
        }
        if (depth < 12 && Math.min(toA - fromA, toB - fromB) > 512) {
            List<Anchor> anchors = anchors(a, fromA, toA, b, fromB, toB);
            if (!anchors.isEmpty()) {
                int x = fromA, y = fromB;
                for (Anchor anchor : anchors) {
                    if (anchor.a < x || anchor.b < y) continue;
                    align(a, x, anchor.a, b, y, anchor.b, depth + 1);
                    x = anchor.a + ANCHOR;
                    y = anchor.b + ANCHOR;
                }
                align(a, x, toA, b, y, toB, depth + 1);
                return;
            }
        }
        if (!myers(a, fromA, toA, b, fromB, toB)) {
            coarse = true;
            edits.add(new Edit(fromA, toA, fromB, toB));
        }
    }

    private long hash(int[] s, int at) {
        long hash = 0;
        for (int k = 0; k < ANCHOR; k++) hash = hash * 1000003 + s[at + k];
        return hash;
    }

    private List<Anchor> anchors(int[] a, int af, int at, int[] b, int bf, int bt) {
        var positions = new HashMap<Long, Integer>();
        for (int j = bf; j + ANCHOR <= bt; j++) {
            long h = hash(b, j);
            positions.merge(h, j, (old, value) -> -1);
        }
        var candidates = new ArrayList<Anchor>();
        for (int i = af; i + ANCHOR <= at; i += ANCHOR) {
            Integer j = positions.get(hash(a, i));
            if (j != null && j >= 0 && Arrays.equals(a, i, i + ANCHOR, b, j, j + ANCHOR))
                candidates.add(new Anchor(i, j));
        }
        // Longest increasing target positions: moved/reordered text cannot shift the remainder.
        int n = candidates.size(), size = 0;
        int[] tails = new int[n], previous = new int[n];
        for (int i = 0; i < n; i++) {
            int lo = 0, hi = size;
            while (lo < hi) {
                int mid = (lo + hi) / 2;
                if (candidates.get(tails[mid]).b < candidates.get(i).b) lo = mid + 1;
                else hi = mid;
            }
            previous[i] = lo == 0 ? -1 : tails[lo - 1];
            tails[lo] = i;
            if (lo == size) size++;
        }
        var out = new ArrayList<Anchor>();
        for (int i = size == 0 ? -1 : tails[size - 1]; i >= 0; i = previous[i])
            out.add(candidates.get(i));
        Collections.reverse(out);
        return out;
    }

    private int value(int[] v, int d, int k) {
        return k < -d || k > d ? -1 : v[k + d];
    }

    private boolean myers(int[] a, int af, int at, int[] b, int bf, int bt) {
        int n = at - af, m = bt - bf;
        var trace = new ArrayList<int[]>();
        int cells = 0;
        for (int d = 0; d <= n + m; d++) {
            if ((cells += 2 * d + 1) > MAX_TRACE || work > 20_000_000) return false;
            int[] v = new int[2 * d + 1];
            int[] prev = d == 0 ? null : trace.get(d - 1);
            for (int k = -d; k <= d; k += 2) {
                int x =
                        d == 0
                                ? 0
                                : k == -d
                                                || (k != d
                                                        && value(prev, d - 1, k - 1)
                                                                < value(prev, d - 1, k + 1))
                                        ? value(prev, d - 1, k + 1)
                                        : value(prev, d - 1, k - 1) + 1;
                int y = x - k;
                while (x < n && y < m && a[af + x] == b[bf + y]) {
                    x++;
                    y++;
                    work++;
                }
                work++;
                v[k + d] = x;
                if (x >= n && y >= m) {
                    trace.add(v);
                    backtrack(trace, n, m, af, bf);
                    return true;
                }
            }
            trace.add(v);
        }
        return false;
    }

    private void backtrack(List<int[]> trace, int x, int y, int af, int bf) {
        var reverse = new ArrayList<Edit>();
        for (int d = trace.size() - 1; d > 0; d--) {
            int k = x - y;
            int[] prev = trace.get(d - 1);
            int pk =
                    k == -d || (k != d && value(prev, d - 1, k - 1) < value(prev, d - 1, k + 1))
                            ? k + 1
                            : k - 1;
            int px = value(prev, d - 1, pk), py = px - pk;
            while (x > px && y > py) {
                x--;
                y--;
            }
            reverse.add(new Edit(af + px, af + x, bf + py, bf + y));
            x = px;
            y = py;
        }
        Collections.reverse(reverse);
        for (Edit e : reverse) {
            if (!edits.isEmpty()) {
                Edit p = edits.getLast();
                if (p.ae == e.a && p.be == e.b) {
                    edits.set(edits.size() - 1, new Edit(p.a, e.ae, p.b, e.be));
                    continue;
                }
            }
            edits.add(e);
        }
    }

    private void equalRows(List<Row> rows, Flow a, int fromA, int toA, Flow b, int fromB, int toB) {
        while (fromA < toA || fromB < toB) {
            int remaining = toA - fromA;
            int count = Math.min(900, remaining);
            if (remaining > 900) {
                int sentenceSplit = -1;
                for (int d = 900; d >= 450; d--) {
                    if (hasNewlineBefore(a, fromA + d) || hasNewlineBefore(b, fromB + d)) {
                        count = d;
                        sentenceSplit = -1;
                        break;
                    }
                    if (sentenceSplit < 0 && sentenceEnd(a.chars[fromA + d - 1]))
                        sentenceSplit = d;
                }
                if (sentenceSplit > 0) count = sentenceSplit;
            }
            rows.add(
                    new Row(
                            rows.size(),
                            "EQUAL",
                            side(a, fromA, fromA + count, true),
                            side(b, fromB, Math.min(toB, fromB + count), false)));
            fromA += count;
            fromB += count;
        }
    }

    private Side side(Flow f, int from, int to, boolean left) {
        if (from == to) return null;
        var spans = new ArrayList<Span>();
        int cursor = from;
        for (Edit e : edits) {
            int start = left ? e.a : e.b, end = left ? e.ae : e.be;
            if (end <= from || start >= to || start == end) continue;
            start = Math.max(from, start);
            end = Math.min(to, end);
            span(spans, f.chars, from, cursor, start, "EQUAL");
            span(spans, f.chars, from, start, end, left ? "DELETE" : "INSERT");
            cursor = end;
        }
        span(spans, f.chars, from, cursor, to, "EQUAL");
        int rawFrom = from == 0 ? 0 : f.offsets[from], rawTo = f.offsets[to];
        var offsets = new ArrayList<Integer>();
        for (int i = from; i <= to; i++) offsets.add(f.offsets[i] - rawFrom);
        var sources = new ArrayList<SourceRange>();
        Source last = null;
        for (int i = rawFrom; i < rawTo; i++) {
            int line = f.lines[i];
            Source source = line < f.doc.sources().size() ? f.doc.sources().get(line) : null;
            if (source == null) continue;
            if (Objects.equals(last, source)) {
                var old = sources.getLast();
                sources.set(
                        sources.size() - 1, new SourceRange(old.start(), i - rawFrom + 1, source));
            } else sources.add(new SourceRange(i - rawFrom, i - rawFrom + 1, source));
            last = source;
        }
        int focus =
                spans.stream()
                        .filter(s -> !s.kind().equals("EQUAL"))
                        .findFirst()
                        .map(Span::start)
                        .orElse(0);
        int focusLine = f.lines[f.offsets[from + focus]];
        Source primary = focusLine < f.doc.sources().size() ? f.doc.sources().get(focusLine) : null;
        return new Side(
                f.lines[rawFrom] + 1,
                new String(f.chars, from, to - from),
                spans,
                new String(f.raw, rawFrom, rawTo - rawFrom),
                primary,
                "flow-" + from + "-" + to,
                offsets,
                sources);
    }

    private void span(List<Span> out, int[] chars, int base, int from, int to, String kind) {
        if (to > from)
            out.add(new Span(kind, from - base, to - base, new String(chars, from, to - from)));
    }
}
