package footprint.desktop;

import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.RadialGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.StrokeLineCap;

import static javafx.scene.paint.Color.web;
import static java.lang.Math.PI;
import static java.lang.Math.abs;
import static java.lang.Math.cos;
import static java.lang.Math.max;
import static java.lang.Math.sin;

/** The same contour drawing vocabulary on the welcome screen, wordmark and data map. */
final class Art {
    private Art() {
    }

    static Canvas mark(double size) {
        Canvas canvas = new Canvas(size, size);
        var g = canvas.getGraphicsContext2D();
        g.scale(size / 48, size / 48);
        g.setLineCap(StrokeLineCap.ROUND);
        g.setLineWidth(2.6);
        g.setStroke(web("#86e4c2"));
        line(g, "M6 38 C-1 27 9 17 14 10 C19 2 32 0 39 8 C45 15 46 27 40 36 C35 44 24 48 14 44");
        line(g, "M20 40 C4 40 6 29 13 20 C18 14 20 7 28 8 C42 9 42 36 26 39");
        line(g, "M34 22 C34 10 24 10 20 19 C17 24 9 33 20 34 C27 35 31 31 33 27");
        line(g, "M22 29 C17 29 24 22 25 20 C29 16 31 26 22 29");
        return canvas;
    }

    private static void line(GraphicsContext g, String path) {
        g.beginPath();
        g.appendSVGPath(path);
        g.stroke();
    }

    /** Organic relief rings, purely decorative. Clipping is handled by the caller. */
    static void contours(GraphicsContext g, double x, double y, double radius, double step,
            double seed, Color ink, double flatten) {
        g.save();
        g.translate(x, y);
        g.rotate(16 * sin(seed));
        g.scale(1, flatten);
        g.setLineWidth(1);
        for (int n = 0; n * step < radius; n++) {
            double r = (n + 1.4) * step;
            g.setStroke(n % 5 == 0 ? ink.deriveColor(0, 1, 1, 1.6) : ink);
            g.beginPath();
            int samples = (int) max(60, r * .8);
            for (int i = 0; i <= samples; i++) {
                double angle = 2 * PI * i / samples;
                double d = r * (1 + .132 * sin(3 * angle + seed + r * .0014)
                        + .076 * cos(5 * angle - seed) + .038 * sin(8 * angle + seed)
                        + .014 * cos(13 * angle - r * .003));
                double u = cos(angle) * d + 6 * sin(r / 50 + seed);
                double v = sin(angle) * d + 8 * sin(r / 62);
                if (i == 0) {
                    g.moveTo(u, v);
                } else {
                    g.lineTo(u, v);
                }
            }
            g.closePath();
            g.stroke();
        }
        g.restore();
    }

    static void backdrop(Canvas canvas, double w, double h) {
        canvas.setWidth(w);
        canvas.setHeight(h);
        var g = canvas.getGraphicsContext2D();
        g.setFill(new RadialGradient(0, 0, .5, .42, .69, true, CycleMethod.NO_CYCLE,
                new Stop(0, web("#182e2c")), new Stop(.58, web("#101f20")), new Stop(1, web("#0c171a"))));
        g.fillRect(0, 0, w, h);
        var ink = web("#68b9a2", .13);
        contours(g, -w * .035, .66 * h, w * .46, 16, 5.2, ink, 1.1);
        contours(g, w * .98, h * .22, w * .39, 15, 2.7, ink, 1.45);
        contours(g, w * .8, h * 1.2, w * .26, 16, 1.2, ink, 1);
        g.setFill(new LinearGradient(0, 0, 1, 0, true, CycleMethod.NO_CYCLE,
                new Stop(0, Color.TRANSPARENT), new Stop(.33, web("#101f20", .83)),
                new Stop(.5, web("#162c2a", .78)), new Stop(.67, web("#101f20", .83)),
                new Stop(1, Color.TRANSPARENT)));
        g.fillRect(0, 0, w, h);
        g.setStroke(web("#95cbba", .21));
        for (double i = w / 2 % 108; i < w; i += 108) {
            for (double j = h / 2 % 108; j < h; j += 108) {
                if (abs(i - w / 2) < 280 && abs(j - h / 2) < 260) {
                    continue;
                }
                g.strokeLine(i - 3, j, i + 3, j);
                g.strokeLine(i, j - 3, i, j + 3);
            }
        }
    }

    // Stacked paper coastlines, drawn in a 480 x 252 coordinate system.
    static Canvas island() {
        var canvas = new Canvas(544, 264);
        var g = canvas.getGraphicsContext2D();
        g.translate(32, 0);
        g.setLineCap(StrokeLineCap.ROUND);
        for (int i = 0; i < 5; i++) {
            g.setGlobalAlpha(.5 - i * .085);
            ring(g, 240, 156, 162 + 16 * i, 65 + 6 * i, .6, null, "#67bfae");
        }
        g.setGlobalAlpha(1);
        terrace(g, 239, 154, 153, 64, .6, "#185254", "#277872", "#48988a");
        terrace(g, 238, 144, 143, 57, .6, "#1a635d", "#399788", "#69b59c");
        terrace(g, 237, 135, 128, 48, .8, "#277e6c", "#63b894", "#95d4ad");
        terrace(g, 214, 124, 92, 40, 1.3, "#468e70", "#8dcc99", "#bce7ab");
        terrace(g, 196, 111, 63, 29, 1.5, "#63a279", "#bedb9c", "#e7edb4");
        terrace(g, 196, 97, 45, 20, 1.5, "#92b374", "#e0e6ac", "#fff4c6");
        terrace(g, 196, 85, 29, 13, 1.5, "#b2bc78", "#f7e9b5", "#fff5d5");
        terrace(g, 315, 132, 46, 22, -1.5, "#428e76", "#8acb94", "#c5e1a3");
        terrace(g, 318, 123, 32, 14, -1.5, "#699e6c", "#bfdc90", "#efeab9");
        terrace(g, 68, 169, 22, 10, 4, "#1a5453", "#448e7b", "#69b89f");
        terrace(g, 392, 118, 18, 8, 2, "#1a5453", "#448e7b", "#69b89f");
        terrace(g, 356, 194, 27, 11, 3, "#1e635a", "#67b897", "#95d4ad");
        ring(g, 210, 165, 36, 12, 3, "#267773", "#a9dfbf");
        ring(g, 210, 167, 30, 8, 3, "#3b9790", "#55a59b");
        g.setStroke(web("#fff4d0"));
        g.setLineWidth(2);
        g.setLineDashes(3, 5);
        line(g, "M296 189 C335 157 238 163 260 139 S205 115 205 88");
        g.setLineDashes();
        g.setFill(web("#faf4d5"));
        g.fillOval(292, 185, 8, 8);
        for (double[] t : new double[][] {{134, 131, 22}, {148, 136, 35}, {161, 143, 23}, {281, 120, 23},
                {314, 124, 39}, {329, 128, 26}, {341, 147, 21}, {177, 164, 22}, {152, 167, 28}, {356, 194, 20}}) {
            pine(g, t[0], t[1], t[2]);
        }
        g.setStroke(web("#354e42"));
        g.strokeLine(196, 84, 196, 58);
        g.setStroke(web("#f6edce"));
        g.strokeLine(196, 62, 196, 23);
        g.setFill(web("#ffac66"));
        g.beginPath();
        g.appendSVGPath("M197 24 C209 17 218 32 237 25 Q219 36 235 43 C218 50 211 36 197 42 Z");
        g.fill();
        g.setFill(web("#fff3c9"));
        g.fillOval(193, 19, 6, 6);
        g.setStroke(web("#9dcebc"));
        g.setLineWidth(1.6);
        line(g, "M269 67 q5 -2 9 3 q1 -6 8 -7 M292 52 q4 -2 7 2 q1 -4 6 -5 M309 69 q5 -3 9 1 q0 -5 6 -7");
        return canvas;
    }

    private static void pine(GraphicsContext g, double x, double y, double size) {
        g.save();
        g.translate(x, y);
        g.scale(size / 32, size / 32);
        g.setFill(web("#0c4842", .32));
        g.fillOval(-4, -2, 20, 4);
        g.setFill(web("#1f4a3e"));
        g.fillRect(-1, -8, 2, 8);
        for (int i = 0; i < 3; i++) {
            double r = 9 - i * 1.6;
            double h = -4 - i * 6;
            g.setFill(web("#135246"));
            g.fillPolygon(new double[] {-r, 0, r}, new double[] {h, h - 16, h}, 3);
            g.setFill(web("#28725c"));
            g.fillPolygon(new double[] {-r, 0, -1}, new double[] {h, h - 16, h}, 3);
        }
        g.restore();
    }

    private static void terrace(GraphicsContext g, double x, double y, double w, double h,
            double seed, String edge, String fill, String lip) {
        for (int i = 8; i > 0; i--) {
            ring(g, x, y + i, w, h, seed, edge, null);
        }
        ring(g, x, y, w, h, seed, fill, lip);
    }

    private static void ring(GraphicsContext g, double x, double y, double w, double h, double seed,
            String fill, String stroke) {
        g.beginPath();
        for (int i = 0; i <= 160; i++) {
            double a = i * PI / 80;
            double r = 1 + .074 * cos(4 * a + seed) + .11 * sin(3 * a - seed) + .063 * sin(7 * a + seed)
                    + .024 * cos(11 * a);
            double u = x + w * r * cos(a);
            double v = y + h * r * sin(a);
            if (i == 0) {
                g.moveTo(u, v);
            } else {
                g.lineTo(u, v);
            }
        }
        g.closePath();
        if (fill != null) {
            g.setFill(web(fill));
            g.fill();
        }
        if (stroke != null) {
            g.setStroke(web(stroke));
            g.stroke();
        }
    }
}
