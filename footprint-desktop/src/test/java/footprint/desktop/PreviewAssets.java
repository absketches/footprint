package footprint.desktop;

import javafx.scene.Scene;
import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.scene.paint.Color;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** Optional image export, independent of the UI checks. */
final class PreviewAssets {
    private PreviewAssets() {
    }

    static void capture(Scene scene, String name) {
        String directory = System.getProperty("footprint.preview.dir");
        if (directory != null) {
            save(scene.snapshot(null), new File(directory, name + ".png"));
        }
    }

    static void exportIcon() throws IOException {
        var folder = Files.createDirectories(Path.of("footprint-desktop/target/Footprint.iconset"));
        var params = new SnapshotParameters();
        params.setFill(Color.TRANSPARENT);
        for (int size : new int[] {16, 32, 128, 256, 512}) {
            for (int factor : new int[] {1, 2}) {
                int w = size * factor;
                var canvas = new Canvas(w, w);
                var g = canvas.getGraphicsContext2D();
                g.setFill(Color.web("#142a2a"));
                g.fillRoundRect(w * .08, w * .08, w * .84, w * .84, w * .38, w * .38);
                var logo = Art.mark(w * .66);
                g.drawImage(logo.snapshot(params, null), w * .17, w * .17);
                String file = "icon_" + size + "x" + size + (factor == 1 ? "" : "@2x") + ".png";
                save(canvas.snapshot(params, null), folder.resolve(file).toFile());
            }
        }
    }

    private static void save(WritableImage image, File file) {
        int w = (int) image.getWidth();
        int h = (int) image.getHeight();
        var out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int[] rgb = new int[w * h];
        image.getPixelReader().getPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), rgb, 0, w);
        out.setRGB(0, 0, w, h, rgb, 0, w);
        try {
            ImageIO.write(out, "png", file);
        } catch (IOException ex) {
            throw new RuntimeException(ex);
        }
    }
}
