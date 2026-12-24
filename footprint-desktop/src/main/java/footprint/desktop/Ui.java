package footprint.desktop;

import footprint.core.Entry;
import footprint.core.Scan;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Control;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.shape.StrokeLineJoin;
import javafx.util.Duration;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

final class Ui {
    private Ui() {
    }

    static final String MINT = "#8ae3c4"; // Active controls and recent items
    static final String INK = "#102924"; // Dark foreground on mint
    static final String SOFT = "#a0b4b1"; // Secondary icons
    static final String WHITE = "#eef5ef"; // High-contrast foreground
    static final List<String> PALETTE = List.of(MINT, "#efb974", "#89b9ef", "#df9992", "#b3a5e8",
            "#a8cf86", "#6dc9d9", "#dac187", "#a9b5b9"); // Folder and category colors

    enum Icon {
        FOLDER("M3 19V5Q3 4 5 4H10L12.5 7H20Q21.5 7 21.5 9V18Q21.5 20 19 20H5Q3 20 3 19Z"),
        FILE("M6 3H14L20 9V20Q20 21 19 21H6Q5 21 5 20V4Q5 3 6 3Z M14 3V9H20 M9 13H16 M9 17H14"),
        COMPASS("M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12Z M16.5 7.5L13.5 13.5L7.5 16.5L10.5 10.5Z"),
        SHIELD("M12 2Q16 5 21 5C21 14 20 18 12 22C4 18 3 14 3 5Q8 5 12 2Z M8 12L11 15L16 9"),
        SEARCH("M17 10A7 7 0 1 1 3 10A7 7 0 1 1 17 10Z M15 15L21 21"),
        REFRESH("M20 5V10H15 M4 19V14H9 M4 10A8.3 8.3 0 0 1 20 10 M20 14A8.3 8.3 0 0 1 4 14"),
        UP("M5 11L12 4L19 11 M12 4V20"),
        RIGHT("M9 5L16 12L9 19"),
        DOWN("M5 9L12 16L19 9"),
        GRID("M3 3H11V21H3Z M15 3H21V10H15Z M15 14H21V21H15Z"),
        LIST("M3 6H5 M3 12H5 M3 18H5 M9 6H21 M9 12H21 M9 18H21"),
        CLOCK("M21.5 12A9.5 9.5 0 1 1 2.5 12A9.5 9.5 0 1 1 21.5 12Z M12 6V12L16 14"),
        PLUS("M5 12H19 M12 5V19"),
        MINUS("M5 12H19"),
        CLOSE("M6 6L18 18 M6 18L18 6"),
        RESET("M4 10V4H10 M14 4H20V10 M20 14V20H14 M10 20H4V14"),
        COPY("M9 8H19Q21 8 21 10V19Q21 21 19 21H10Q8 21 8 19V10Q8 8 9 8Z M4 16Q3 16 3 14V5Q3 3 5 3H14Q16 3 16 5"),
        REVEAL("M13 4H20V11 M20 4L10 14 M9 5H5Q4 5 4 7V18Q4 20 6 20H17Q19 20 19 18V15"),
        FILTER("M3 7H6 M11 7H21 M3 17H13 M18 17H21 M11 7A2.5 2.5 0 1 1 6 7A2.5 2.5 0 1 1 11 7"
                + " M18 17A2.5 2.5 0 1 1 13 17A2.5 2.5 0 1 1 18 17"),
        INFO("M21.5 12A9.5 9.5 0 1 1 2.5 12A9.5 9.5 0 1 1 21.5 12Z M12 11V16 M12 7V7.5"),
        CHECK("M4 13L9 18L20 6"),
        DRAG("M4 15V20H20V15 M12 3V15 M7 10L12 15L17 10");

        final String path; // SVG outline on a 24-unit grid

        Icon(String path) {
            this.path = path;
        }
    }

    static StackPane icon(Icon type, double size, String color) {
        var path = new SVGPath();
        paintIcon(path, type, color);
        return icon(path, size);
    }

    static void paintIcon(SVGPath path, Icon type, String color) {
        path.setContent(type.path);
        path.setStroke(Color.web(color));
        path.setStrokeWidth(type == Icon.RIGHT ? 2.2 : 1.8);
    }

    static StackPane icon(SVGPath path, double size) {
        path.setFill(null);
        path.setStrokeLineCap(StrokeLineCap.ROUND);
        path.setStrokeLineJoin(StrokeLineJoin.ROUND);
        path.setScaleX(size / 24);
        path.setScaleY(size / 24);
        var box = new StackPane(path);
        box.setMinSize(size, size);
        box.setPrefSize(size, size);
        box.setMaxSize(size, size);
        return box;
    }

    static Label label(String text, String style) {
        Label l = new Label(text);
        if (!style.isEmpty()) {
            l.getStyleClass().add(style);
        }
        return l;
    }

    static Button button(String text, Icon icon, String style, Runnable action) {
        var b = new Button(text);
        b.getStyleClass().add(style);
        if (icon != null) {
            b.setGraphic(icon(icon, 17, style.equals("primary") ? INK : WHITE));
        }
        b.setOnAction(event -> action.run());
        b.setMnemonicParsing(false);
        return b;
    }

    static Button tool(Icon type, String hint, Runnable action) {
        var button = button("", type, "tool", action);
        button.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        button.setAccessibleText(hint);
        tooltip(button, hint);
        return button;
    }

    static void tooltip(Node node, String hint) {
        if (node instanceof Control control && control.getTooltip() != null) {
            control.getTooltip().setText(hint);
            return;
        }
        var tip = new Tooltip(hint);
        tip.setShowDelay(Duration.millis(350));
        if (node instanceof Control control) {
            control.setTooltip(tip);
        } else {
            Tooltip.install(node, tip);
        }
    }

    static HBox row(double gap, Node... nodes) {
        var row = new HBox(gap, nodes);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    static HBox brand() {
        return row(10, Art.mark(33), label("Footprint", "brand"));
    }

    static Region spacer() {
        return grow(new Region());
    }

    static <T extends Region> T grow(T r) {
        HBox.setHgrow(r, Priority.ALWAYS);
        VBox.setVgrow(r, Priority.ALWAYS);
        r.setMaxWidth(Double.MAX_VALUE);
        return r;
    }

    static Region rule(boolean vertical) {
        Region line = new Region();
        line.setStyle("-fx-background-color: #2a393c;");
        if (vertical) {
            line.setPrefWidth(1);
            line.setMaxHeight(26);
        } else {
            line.setPrefHeight(1);
            line.setMinHeight(1);
            VBox.setMargin(line, new Insets(7, 0, 9, 0));
        }
        return line;
    }

    private static final Pattern LINE_BREAK = Pattern.compile("\\R"); // Includes CRLF and Unicode separators

    /** Display only. Keep the original name or path for search, copy and reveal. */
    static String singleLine(Path path) {
        return LINE_BREAK.matcher(path.toString()).replaceAll("↵");
    }

    static String amount(Scan scan, Entry item) {
        String value = size(item.allocatedBytes());
        return item.folder() && scan.partial(item.path()) ? value + " (partial)" : value;
    }

    private static final String[] UNITS = {"kB", "MB", "GB", "TB", "PB", "EB"}; // Decimal disk sizes

    static String size(long bytes) {
        if (bytes < 1000) {
            return bytes + " B";
        }
        double n = bytes;
        int i = -1;
        do {
            n /= 1000;
            i++;
        } while (n >= 999.95);
        String value = String.format(Locale.ROOT, "%.1f", n);
        if (value.endsWith(".0")) {
            value = value.substring(0, value.length() - 2);
        }
        return value + " " + UNITS[i];
    }

    static String count(long n) {
        return String.format(Locale.US, "%,d", n) + (n == 1 ? " file" : " files");
    }

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
            .withZone(ZoneId.systemDefault());

    static String date(Instant at) {
        return at == null ? "Unknown" : DATE.format(at);
    }

    private static final DateTimeFormatter STAMP = DateTimeFormatter
            .ofPattern("d MMM yyyy  HH:mm:ss", Locale.ENGLISH)
            .withZone(ZoneId.systemDefault());

    static String stamp(Instant at) {
        return at == null ? "Unknown" : STAMP.format(at);
    }
}
