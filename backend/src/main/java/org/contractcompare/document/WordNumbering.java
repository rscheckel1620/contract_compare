package org.contractcompare.document;

import java.math.BigInteger;
import java.util.*;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.contractcompare.common.AppException;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.CTLvl;

/** Materializes actual numbering definitions; missing definitions never become guessed labels. */
final class WordNumbering {
    private final Map<BigInteger, int[]> counts = new HashMap<>();

    private CTLvl level(XWPFParagraph p, int index) {
        var numbering = p.getDocument().getNumbering();
        if (numbering == null || numbering.getNum(p.getNumID()) == null) throw unsupported();
        var num = numbering.getNum(p.getNumID()).getCTNum();
        for (var override : num.getLvlOverrideList())
            if (override.getIlvl().intValue() == index && override.isSetLvl())
                return override.getLvl();
        var abstractNum = numbering.getAbstractNum(num.getAbstractNumId().getVal());
        if (abstractNum == null) throw unsupported();
        for (var level : abstractNum.getCTAbstractNum().getLvlList())
            if (level.getIlvl().intValue() == index) return level;
        throw unsupported();
    }

    String prefix(XWPFParagraph p) {
        if (p.getNumID() == null || p.getNumID().signum() == 0) return "";
        int index = p.getNumIlvl() == null ? 0 : p.getNumIlvl().intValue();
        if (index < 0 || index > 8) throw unsupported();
        CTLvl level = level(p, index);
        String format = level.isSetNumFmt() ? level.getNumFmt().getVal().toString() : "decimal";
        if (format.equals("none")) return "";
        String label = level.isSetLvlText() ? level.getLvlText().getVal() : "%" + (index + 1) + ".";
        int[] values =
                counts.computeIfAbsent(
                        p.getNumID(),
                        ignored -> {
                            int[] initial = new int[9];
                            Arrays.fill(initial, Integer.MIN_VALUE);
                            return initial;
                        });
        if (values[index] == Integer.MIN_VALUE) {
            values[index] = level.isSetStart() ? level.getStart().getVal().intValue() : 1;
            var num = p.getDocument().getNumbering().getNum(p.getNumID()).getCTNum();
            for (var override : num.getLvlOverrideList())
                if (override.getIlvl().intValue() == index && override.isSetStartOverride())
                    values[index] = override.getStartOverride().getVal().intValue();
        } else values[index]++;
        for (int child = index + 1; child < 9; child++) {
            // Default restart is after the previous level. Explicit never-restart is retained.
            try {
                CTLvl sub = level(p, child);
                if (!sub.isSetLvlRestart() || sub.getLvlRestart().getVal().intValue() == index + 1)
                    values[child] = Integer.MIN_VALUE;
            } catch (AppException ignored) {
                values[child] = Integer.MIN_VALUE;
            }
        }
        for (int i = 0; i <= index; i++)
            if (label.contains("%" + (i + 1))) {
                CTLvl item = level(p, i);
                int number =
                        values[i] == Integer.MIN_VALUE
                                ? (item.isSetStart() ? item.getStart().getVal().intValue() : 1)
                                : values[i];
                String itemFormat =
                        item.isSetNumFmt() ? item.getNumFmt().getVal().toString() : "decimal";
                label = label.replace("%" + (i + 1), format(number, itemFormat));
            }
        return label;
    }

    private String format(int value, String format) {
        return switch (format) {
            case "decimal" -> Integer.toString(value);
            case "decimalZero" -> String.format(Locale.ROOT, "%02d", value);
            case "upperLetter", "lowerLetter" -> letters(value, format.equals("upperLetter"));
            case "upperRoman", "lowerRoman" -> roman(value, format.equals("upperRoman"));
            case "chineseCounting", "chineseCountingThousand", "ideographTraditional" ->
                    chinese(value);
            default -> throw unsupported();
        };
    }

    private String letters(int value, boolean upper) {
        if (value < 1 || value > 1000000) throw unsupported();
        var result = new StringBuilder();
        while (value > 0) {
            value--;
            result.append((char) ((upper ? 'A' : 'a') + value % 26));
            value /= 26;
        }
        return result.reverse().toString();
    }

    private String roman(int value, boolean upper) {
        if (value < 1 || value > 3999) throw unsupported();
        int[] numbers = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] symbols = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        var result = new StringBuilder();
        for (int i = 0; i < numbers.length; i++)
            while (value >= numbers[i]) {
                result.append(symbols[i]);
                value -= numbers[i];
            }
        return upper ? result.toString() : result.toString().toLowerCase(Locale.ROOT);
    }

    private String chinese(int value) {
        if (value < 1 || value > 9999) throw unsupported();
        String digits = "零一二三四五六七八九", units = "千百十";
        var out = new StringBuilder();
        boolean zero = false;
        for (int divisor = 1000, index = 0; divisor >= 1; divisor /= 10, index++) {
            int digit = value / divisor;
            value %= divisor;
            if (digit == 0) {
                if (!out.isEmpty() && value > 0) zero = true;
                continue;
            }
            if (zero) out.append('零');
            zero = false;
            if (!(digit == 1 && divisor == 10 && out.isEmpty())) out.append(digits.charAt(digit));
            if (divisor > 1) out.append(units.charAt(index));
        }
        return out.toString();
    }

    private AppException unsupported() {
        return new AppException(422, "UNSUPPORTED_NUMBERING", "文档自动编号定义无法可靠读取，请转换为普通编号或 PDF 后重试");
    }
}
