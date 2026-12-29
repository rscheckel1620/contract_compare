package org.contractcompare.document;

import java.awt.geom.Point2D;
import java.io.IOException;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;

/** PDFBox's stream engine visits both inline images and images nested in forms. */
final class ImageDetector extends PDFGraphicsStreamEngine {
    private boolean found;
    private Point2D point = new Point2D.Float();

    private ImageDetector(PDPage page) {
        super(page);
    }

    static boolean containsImages(PDPage page) throws IOException {
        var detector = new ImageDetector(page);
        detector.processPage(page);
        return detector.found;
    }

    @Override
    public void drawImage(PDImage image) {
        found = true;
    }

    @Override
    public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
        point = p0;
    }

    @Override
    public void clip(int rule) {}

    @Override
    public void moveTo(float x, float y) {
        point = new Point2D.Float(x, y);
    }

    @Override
    public void lineTo(float x, float y) {
        point = new Point2D.Float(x, y);
    }

    @Override
    public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
        point = new Point2D.Float(x3, y3);
    }

    @Override
    public Point2D getCurrentPoint() {
        return point;
    }

    @Override
    public void closePath() {}

    @Override
    public void endPath() {}

    @Override
    public void strokePath() {}

    @Override
    public void fillPath(int rule) {}

    @Override
    public void fillAndStrokePath(int rule) {}

    @Override
    public void shadingFill(COSName name) {}
}
