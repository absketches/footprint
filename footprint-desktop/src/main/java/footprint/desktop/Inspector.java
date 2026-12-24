package footprint.desktop;

import footprint.core.Entry;
import footprint.core.ItemPaths;
import footprint.core.Scan;
import javafx.geometry.Insets;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;

import static footprint.desktop.Ui.Icon.CLOSE;
import static footprint.desktop.Ui.Icon.FILE;
import static footprint.desktop.Ui.Icon.FOLDER;
import static footprint.desktop.Ui.Icon.RIGHT;
import static footprint.desktop.Ui.amount;
import static footprint.desktop.Ui.button;
import static footprint.desktop.Ui.count;
import static footprint.desktop.Ui.grow;
import static footprint.desktop.Ui.icon;
import static footprint.desktop.Ui.label;
import static footprint.desktop.Ui.row;
import static footprint.desktop.Ui.rule;
import static footprint.desktop.Ui.singleLine;
import static footprint.desktop.Ui.spacer;
import static footprint.desktop.Ui.tool;
import static footprint.desktop.Ui.tooltip;

final class Inspector {
    private Inspector() {
    }

    static void display(VBox panel, Scan scan, ExplorerState state, String name, Function<Entry, String> colorFor,
            ItemActions actions, Consumer<Entry> enter, Consumer<Entry> containing, Runnable reset) {
        var item = state.selected();
        panel.setPadding(new Insets(16, 20, 20, 20));
        var clear = tool(CLOSE, "Clear selection", reset);
        clear.setId("clear-selection");
        var header = row(8, label("Details", "eyebrow"), spacer(), clear);
        var title = label(name, "detail-name");
        var paths = ItemPaths.of(scan, item);
        var relative = item.path();
        var rootName = singleLine(scan.root().getFileName());
        var path = label(relative.equals(Scan.ROOT) ? singleLine(scan.root())
                : rootName + " / " + singleLine(relative).replace(relative.getFileSystem().getSeparator(), " / "),
                "muted");
        tooltip(title, name);
        tooltip(path, paths.fullPath() == null ? path.getText() : singleLine(paths.fullPath()));
        var identity = new VBox(4, title, path);
        var symbol = new Canvas(64, 54);
        var g = symbol.getGraphicsContext2D();
        g.scale(2.5, 2.5);
        var hue = colorFor.apply(item);
        var color = Color.web(hue);
        g.beginPath();
        g.appendSVGPath((item.folder() ? FOLDER : FILE).path);
        g.setFill(color.deriveColor(0, 1, 1, .25));
        g.fill();
        g.setStroke(color);
        g.setLineWidth(1);
        g.stroke();
        g.clip();
        Art.contours(g, 19, 17, 26, 2.7, 3.5, color.deriveColor(0, 1, 1, .48), .79);
        actions.attach(identity, item);
        actions.attach(symbol, item);
        identity.getChildren().add(actions.copyButtons(paths));
        var tools = row(6, symbol, spacer());
        if (paths.fullPath() != null) {
            tools.getChildren().add(actions.revealButton(item));
        }
        panel.getChildren().setAll(header, tools, identity);

        Label total = label(amount(scan, item), "detail-size");
        tooltip(total, String.format(Locale.US, "%,d bytes", item.allocatedBytes()));
        panel.getChildren().add(new VBox(4, label("Size on disk", "muted"), total));
        if (scan.total().allocatedBytes() > 0) {
            double ratio = (double) item.allocatedBytes() / scan.total().allocatedBytes();
            var bar = new ProgressBar(ratio);
            bar.setStyle("-fx-accent: " + hue + ";");
            bar.setMaxWidth(Double.MAX_VALUE);
            bar.getStyleClass().add("share");
            var pct = ratio > 0 && ratio < .001 ? "< 0.1%" : String.format(Locale.ROOT, "%.1f%%", ratio * 100);
            panel.getChildren().add(new VBox(8, bar, label(pct + " of " + rootName, "muted")));
        }
        panel.getChildren().addAll(rule(false),
                field("Type", item.folder() ? "Folder" : item.category().toString()));
        if (item.folder()) {
            panel.getChildren().add(field("Contains", count(item.files())));
        }
        panel.getChildren().add(field("Modified", state.mode().modified(item.modified())));
        if (item.folder() && item.files() > 0) {
            var largest = new VBox(3);
            scan.children(relative).stream().limit(3).forEach(child -> {
                var b = button("", null, "child", () -> enter.accept(child));
                b.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
                b.setMaxWidth(Double.MAX_VALUE);
                var size = label(amount(scan, child), "muted");
                size.setMinWidth(Region.USE_PREF_SIZE);
                String childName = singleLine(child.component());
                var row = row(8, icon(child.folder() ? FOLDER : FILE, 15, colorFor.apply(child)),
                        grow(label(childName, "")), size);
                row.prefWidthProperty().bind(b.widthProperty().subtract(12));
                b.setGraphic(row);
                b.setAccessibleText(childName + " " + size.getText());
                tooltip(b, childName);
                actions.attach(b, child);
                largest.getChildren().add(b);
            });
            panel.getChildren().addAll(rule(false), label("Largest items", "eyebrow"), largest);
        }

        panel.getChildren().add(spacer());
        if (!relative.equals(Scan.ROOT)) {
            var jump = button(item.folder() ? "Explore folder" : "Containing folder",
                    item.folder() ? RIGHT : FOLDER, "outline", () -> {
                        if (item.folder()) {
                            enter.accept(item);
                        } else {
                            containing.accept(item);
                        }
                    });
            jump.setMaxWidth(Double.MAX_VALUE);
            jump.setId("explore");
            panel.getChildren().add(jump);
        }
    }

    private static HBox field(String name, String value) {
        return row(8, label(name, "muted"), spacer(), label(value, ""));
    }

}
