package org.contractcompare.document;

import java.io.IOException;
import java.util.*;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

/** Keeps PDF line geometry as provenance; comparison itself never aligns by these lines. */
final class PositionedPdfText extends PDFTextStripper {
    record Line(String text, double x, double y, double right, double bottom) {}

    private final List<Line> lines = new ArrayList<>();
    private final StringBuilder current = new StringBuilder();
    private double x = Double.MAX_VALUE, y = Double.MAX_VALUE, right, bottom;

    PositionedPdfText(int page) throws IOException {
        setSortByPosition(true);
        setStartPage(page);
        setEndPage(page);
    }

    @Override
    protected void writeString(String text, List<TextPosition> positions) throws IOException {
        current.append(text);
        for (var p : positions) {
            x = Math.min(x, p.getXDirAdj());
            y = Math.min(y, p.getYDirAdj() - p.getHeightDir());
            right = Math.max(right, p.getXDirAdj() + p.getWidthDirAdj());
            bottom = Math.max(bottom, p.getYDirAdj());
        }
        super.writeString(text, positions);
    }

    @Override
    protected void writeWordSeparator() throws IOException {
        current.append(' ');
        super.writeWordSeparator();
    }

    @Override
    protected void writeLineSeparator() throws IOException {
        flushLine();
        super.writeLineSeparator();
    }

    @Override
    protected void writeParagraphEnd() throws IOException {
        flushLine();
        super.writeParagraphEnd();
    }

    List<Line> lines() {
        flushLine();
        return List.copyOf(lines);
    }

    private void flushLine() {
        if (!current.isEmpty()) {
            lines.add(new Line(current.toString(), x, y, right, bottom));
            current.setLength(0);
            x = y = Double.MAX_VALUE;
            right = bottom = 0;
        }
    }
}
