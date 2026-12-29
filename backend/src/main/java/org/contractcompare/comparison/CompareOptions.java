package org.contractcompare.comparison;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.contractcompare.common.AppException;

/**
 * Explicit opt-in comparison options. Every option defaults to false/empty so standard contract
 * comparisons never silently hide headers, footers, footnotes, punctuation, case, or custom text.
 */
public record CompareOptions(
        boolean ignoreHeadersFooters,
        boolean ignoreFootnotes,
        boolean ignoreFullHalfWidth,
        boolean ignorePunctuation,
        boolean ignoreCase,
        List<String> ignorePatterns) {

    public static final int MAX_PATTERNS = 20;
    public static final int MAX_PATTERN_LENGTH = 120;
    public static final int MAX_TOTAL_PATTERN_CHARS = 1000;

    public static final CompareOptions DEFAULTS =
            new CompareOptions(false, false, false, false, false, List.of());

    public CompareOptions {
        ignorePatterns = ignorePatterns == null ? List.of() : List.copyOf(ignorePatterns);
    }

    public record MatchRange(int startCp, int endCp, String matchedText, String rule) {}

    public record CompiledRule(String raw, Pattern pattern) {}

    public boolean hasAny() {
        return ignoreHeadersFooters
                || ignoreFootnotes
                || ignoreFullHalfWidth
                || ignorePunctuation
                || ignoreCase
                || !ignorePatterns.isEmpty();
    }

    public static List<String> parsePatterns(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        if (raw.length() > MAX_TOTAL_PATTERN_CHARS)
            throw new AppException(
                    400,
                    "INVALID_IGNORE_RULES",
                    "自定义忽略规则总长度不能超过 " + MAX_TOTAL_PATTERN_CHARS + " 字符");
        var out = new ArrayList<String>();
        for (String line : raw.replace("\r\n", "\n").replace('\r', '\n').split("\n")) {
            String trimmed = line.strip();
            if (trimmed.isEmpty()) continue;
            if (trimmed.length() > MAX_PATTERN_LENGTH)
                throw new AppException(
                        400,
                        "INVALID_IGNORE_RULES",
                        "单条自定义忽略规则不能超过 " + MAX_PATTERN_LENGTH + " 字符");
            if (out.size() >= MAX_PATTERNS)
                throw new AppException(
                        400,
                        "INVALID_IGNORE_RULES",
                        "自定义忽略规则最多支持 " + MAX_PATTERNS + " 条");
            compileSingle(trimmed, false);
            out.add(trimmed);
        }
        return List.copyOf(out);
    }

    public static String serializePatterns(List<String> patterns) {
        return patterns == null || patterns.isEmpty() ? "" : String.join("\n", patterns);
    }

    public List<CompiledRule> compileRules() {
        if (ignorePatterns.isEmpty()) return List.of();
        var compiled = new ArrayList<CompiledRule>(ignorePatterns.size());
        for (String rule : ignorePatterns) compiled.add(compileSingle(rule, ignoreCase));
        return compiled;
    }

    private static CompiledRule compileSingle(String rule, boolean caseInsensitive) {
        boolean regex = rule.length() >= 3 && rule.startsWith("/") && rule.endsWith("/");
        String expr = regex ? rule.substring(1, rule.length() - 1) : Pattern.quote(rule);
        if (regex && expr.isBlank())
            throw new AppException(400, "INVALID_IGNORE_RULES", "正则表达式忽略规则不能为空：" + rule);
        int flags = Pattern.UNICODE_CASE;
        if (caseInsensitive) flags |= Pattern.CASE_INSENSITIVE;
        try {
            Pattern p = Pattern.compile(expr, flags);
            // Reject regexes that match empty strings to prevent zero-length infinite loops.
            if (regex && p.matcher("").matches())
                throw new AppException(400, "INVALID_IGNORE_RULES", "自定义忽略正则不能匹配空内容：" + rule);
            return new CompiledRule(rule, p);
        } catch (PatternSyntaxException e) {
            throw new AppException(400, "INVALID_IGNORE_RULES", "自定义忽略规则正则语法有误：" + rule);
        }
    }

    /**
     * Finds non-overlapping rule matches within a single line (returned in Unicode codepoint
     * offsets so callers can align directly with codepoint arrays).
     */
    public static List<MatchRange> findMatches(String text, List<CompiledRule> rules) {
        if (text == null || text.isEmpty() || rules.isEmpty()) return List.of();
        int[] charToCp = new int[text.length() + 1];
        int cp = 0;
        for (int i = 0; i < text.length(); ) {
            charToCp[i] = cp;
            int step = Character.charCount(text.codePointAt(i));
            for (int k = 1; k < step && i + k < text.length(); k++) charToCp[i + k] = cp;
            i += step;
            cp++;
        }
        charToCp[text.length()] = cp;

        var raw = new ArrayList<MatchRange>();
        for (CompiledRule rule : rules) {
            Matcher m = rule.pattern().matcher(text);
            int guard = 0;
            while (m.find() && guard++ < 500) {
                if (m.end() <= m.start()) continue;
                raw.add(
                        new MatchRange(
                                charToCp[m.start()],
                                charToCp[m.end()],
                                m.group(),
                                rule.raw()));
            }
        }
        if (raw.isEmpty()) return List.of();
        raw.sort(
                Comparator.comparingInt(MatchRange::startCp)
                        .thenComparing(Comparator.comparingInt(MatchRange::endCp).reversed()));
        var merged = new ArrayList<MatchRange>();
        int lastEnd = -1;
        for (MatchRange r : raw) {
            if (r.startCp() >= lastEnd) {
                merged.add(r);
                lastEnd = r.endCp();
            }
        }
        return merged;
    }

    /**
     * Returns true if removing all matched custom ignore patterns leaves only whitespace.
     */
    public static boolean matchesWholeLine(String line, List<CompiledRule> rules) {
        if (line == null || line.isBlank() || rules.isEmpty()) return false;
        var matches = findMatches(line, rules);
        if (matches.isEmpty()) return false;
        int[] cps = line.codePoints().toArray();
        boolean[] masked = new boolean[cps.length];
        for (var m : matches)
            for (int i = Math.max(0, m.startCp()); i < Math.min(cps.length, m.endCp()); i++)
                masked[i] = true;
        for (int i = 0; i < cps.length; i++) {
            if (!masked[i] && !Character.isWhitespace(cps[i]) && !Character.isSpaceChar(cps[i]))
                return false;
        }
        return true;
    }

    public int normalizeCodePoint(int cp) {
        if (ignoreFullHalfWidth) cp = toHalfWidth(cp);
        if (ignoreCase) cp = Character.toLowerCase(cp);
        return cp;
    }

    public boolean isIgnorablePunctuation(int cp) {
        if (!ignorePunctuation) return false;
        int normalized = toHalfWidth(cp);
        // Protect legally critical quantitative/currency/section symbols even when ignoring
        // punctuation (e.g. "5%" vs "5", "￥100" vs "100", "§3").
        if (normalized == '%'
                || normalized == '‰'
                || normalized == '‱'
                || normalized == '$'
                || normalized == '¥'
                || normalized == '￥'
                || normalized == '€'
                || normalized == '£'
                || normalized == '§'
                || normalized == '№'
                || normalized == '°'
                || normalized == '℃') return false;
        int type = Character.getType(cp);
        return type == Character.CONNECTOR_PUNCTUATION
                || type == Character.DASH_PUNCTUATION
                || type == Character.START_PUNCTUATION
                || type == Character.END_PUNCTUATION
                || type == Character.INITIAL_QUOTE_PUNCTUATION
                || type == Character.FINAL_QUOTE_PUNCTUATION
                || type == Character.OTHER_PUNCTUATION;
    }

    public static int toHalfWidth(int cp) {
        if (cp == 0x3000) return ' ';
        if (cp >= 0xFF01 && cp <= 0xFF5E) return cp - 0xFEE0;
        return switch (cp) {
            case '。', '．' -> '.';
            case '、', '，' -> ',';
            case '；' -> ';';
            case '：' -> ':';
            case '！' -> '!';
            case '？' -> '?';
            case '（' -> '(';
            case '）' -> ')';
            case '【', '〔', '［' -> '[';
            case '】', '〕', '］' -> ']';
            case '《', '〈' -> '<';
            case '》', '〉' -> '>';
            case '“', '”', '「', '」', '『', '』' -> '"';
            case '‘', '’' -> '\'';
            case '—', '–', '―', '－' -> '-';
            default -> cp;
        };
    }

    public List<String> activeLabels() {
        var labels = new ArrayList<String>();
        if (ignoreHeadersFooters) labels.add("忽略页眉页脚");
        if (ignoreFootnotes) labels.add("忽略脚注/尾注");
        if (ignoreFullHalfWidth) labels.add("忽略全角/半角差异");
        if (ignorePunctuation) labels.add("忽略标点符号");
        if (ignoreCase) labels.add("忽略英文大小写");
        if (!ignorePatterns.isEmpty()) labels.add("自定义忽略规则（" + ignorePatterns.size() + " 条）");
        return labels;
    }
}
