package footprint.desktop;

import footprint.core.Entry;
import footprint.core.Scan;
import javafx.geometry.VPos;
import javafx.scene.Cursor;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.util.Duration;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import static footprint.desktop.Ui.Icon;
import static footprint.desktop.Ui.amount;
import static footprint.desktop.Ui.button;
import static footprint.desktop.Ui.date;
import static footprint.desktop.Ui.singleLine;
import static footprint.desktop.Ui.size;
import static footprint.desktop.Ui.tooltip;
import static javafx.scene.paint.Color.web;
import static java.lang.Math.clamp;
import static java.lang.Math.cos;
import static java.lang.Math.exp;
import static java.lang.Math.hypot;
import static java.lang.Math.max;
import static java.lang.Math.min;
import static java.lang.Math.round;
import static java.lang.Math.sin;

final class StorageMap extends Region {

    private final Canvas map = new Canvas(); // Base layer for tiles and labels
    private final Canvas highlights = new Canvas(); // Independent hover and selection overlay

    private final Scan scan; // Source of folder totals and dates
    private final Consumer<Entry> select; // Single-click selection
    private final Consumer<Entry> open; // Double-click navigation
    private final Function<Entry, String> hue; // Tile color for the active tab
    private final Button otherItems; // List shortcut for grouped tiles
    private final Consumer<Integer> showZoom; // Updates the toolbar percentage
    private final Text measure = new Text(); // Reused for label width checks
    private final Tooltip tip = new Tooltip(); // Shared by all tiles

    private Entry folder; // Folder currently on the map
    private List<Entry> items = List.of(); // Visible children in size order
    private List<Treemap.Tile> tiles = List.of(); // Geometry for drawing and hit testing
    private Entry selected; // Item shown in Details
    private boolean time; // Color by modification age

    private boolean dragged; // Suppress clicks after panning
    private double zoom = 1; // Scale relative to the fitted layout
    private double dx; // Horizontal pan in pixels
    private double dy; // Vertical pan in pixels
    private double startX; // Pointer X at mouse press
    private double startY; // Pointer Y at mouse press
    private double initialX; // Horizontal pan at mouse press
    private double initialY; // Vertical pan at mouse press
    private Treemap.Tile hover; // Tile under the pointer

    StorageMap(Scan scan, Function<Entry, String> hue, Consumer<Entry> select,
            Consumer<Entry> open, Runnable showList, Consumer<Integer> showZoom) {
        this.scan = scan;
        this.hue = hue;
        this.select = select;
        this.open = open;
        otherItems = button("", Icon.LIST, "link", showList);
        otherItems.setId("other-items");
        otherItems.setVisible(false);
        otherItems.managedProperty().bind(otherItems.visibleProperty());
        this.showZoom = showZoom;
        setId("storage-map");
        setMinSize(0, 0);
        setAccessibleText("Storage map. Switch to list view for keyboard access to visible entries.");
        getChildren().addAll(map, highlights);
        tip.setShowDelay(Duration.millis(380));
        // Change the tooltip before JavaFX handles the move and starts its delay.
        addEventFilter(MouseEvent.MOUSE_MOVED, e -> hover(hit(e.getX(), e.getY())));
        setOnMouseExited(e -> hover(null));
        sceneProperty().addListener((o, old, scene) -> {
            if (scene == null) {
                hover(null);
            }
        });
        setOnMousePressed(e -> {
            requestFocus();
            startX = e.getX();
            startY = e.getY();
            initialX = dx;
            initialY = dy;
            dragged = false;
        });
        setOnMouseDragged(e -> {
            if (!e.isPrimaryButtonDown() || e.isControlDown()) {
                return;
            }
            if (hypot(startX - e.getX(), startY - e.getY()) < 4) {
                return;
            }
            dragged = true;
            if (moveTo(initialX + e.getX() - startX, initialY + e.getY() - startY)) {
                draw();
                setCursor(Cursor.CLOSED_HAND);
            }
        });
        setOnMouseReleased(e -> setCursor(hover == null ? Cursor.DEFAULT : Cursor.HAND));
        setOnMouseClicked(e -> {
            if (e.getButton() != MouseButton.PRIMARY || e.isControlDown() || dragged || !e.isStillSincePress()) {
                return;
            }
            var target = hit(e.getX(), e.getY());
            if (target == null) {
                return;
            }
            if (target.entry() == null) {
                showList.run();
            } else if (e.getClickCount() == 2 && target.entry().folder()) {
                open.accept(target.entry());
            } else {
                select.accept(target.entry());
            }
        });
        setOnScroll(e -> {
            zoomAt(exp(e.getDeltaY() * .004), e.getX(), e.getY());
            e.consume();
        });
        setOnZoom(e -> zoomAt(e.getZoomFactor(), e.getX(), e.getY()));
    }

    Button otherItems() {
        return otherItems;
    }

    private void hover(Treemap.Tile next) {
        if (next == hover) {
            return;
        }
        // Uninstall cancels both a pending delay and an already visible tooltip.
        if (hover != null) {
            Tooltip.uninstall(this, tip);
        }
        hover = next;
        setCursor(next == null ? Cursor.DEFAULT : Cursor.HAND);
        if (next != null) {
            tip.setText(name(next) + "   ·   " + tileSize(next)
                    + (next.entry() == null ? "   ·   Show list" : "\nModified  " + date(next.entry().modified())));
            Tooltip.install(this, tip);
        }
        outline();
    }

    void display(Entry folder, List<Entry> items, boolean time, Entry selected) {
        boolean changed = this.folder != folder;
        this.folder = folder;
        this.items = items;
        this.time = time;
        this.selected = selected;
        if (changed) {
            zoom = 1;
            showZoom.accept(100);
            layoutTiles();
        }
        draw();
    }

    void select(Entry selected) {
        this.selected = selected;
        outline();
    }

    void zoom(double factor) {
        zoomAt(factor, getWidth() / 2, getHeight() / 2);
    }

    private void zoomAt(double factor, double x, double y) {
        double next = clamp(zoom * factor, 1, 5);
        if (next == zoom) {
            return;
        }
        double ratio = next / zoom;
        zoom = next;
        moveTo(x - (x - dx) * ratio, y - (y - dy) * ratio);
        showZoom.accept((int) round(zoom * 100));
        draw();
    }

    private boolean moveTo(double x, double y) {
        double left = clamp(x, getWidth() * (1 - zoom), 0);
        double top = clamp(y, getHeight() * (1 - zoom), 0);
        if (left == dx && top == dy) {
            return false;
        }
        dx = left;
        dy = top;
        return true;
    }

    Entry itemAt(double x, double y) {
        var tile = hit(x, y);
        return tile == null ? null : tile.entry();
    }

    private Treemap.Tile hit(double x, double y) {
        for (var tile : tiles) {
            if (tile.contains((x - dx) / zoom, (y - dy) / zoom)) {
                return tile;
            }
        }
        return null;
    }

    @Override
    protected void layoutChildren() {
        if (map.getWidth() == getWidth() && map.getHeight() == getHeight()) {
            return;
        }
        for (Canvas c : List.of(map, highlights)) {
            c.setWidth(getWidth());
            c.setHeight(getHeight());
        }
        layoutTiles();
        draw();
    }

    private void layoutTiles() {
        if (folder == null) {
            return;
        }
        moveTo(dx, dy);
        tiles = Treemap.layout(items, getWidth(), getHeight(), folder.allocatedBytes());
        // A very small remainder can be narrower than the gutters. Offer it in
        // the toolbar without exaggerating its share of the folder on the map.
        var last = tiles.isEmpty() ? null : tiles.getLast();
        boolean shortcut = last != null && last.entry() == null && last.tooSmall();
        otherItems.setVisible(shortcut);
        if (shortcut) {
            otherItems.setText(name(last));
            tooltip(otherItems, name(last) + " · " + tileSize(last) + " · Show list");
        }
    }

    private void draw() {
        hover(null);
        var g = map.getGraphicsContext2D();
        g.clearRect(0, 0, getWidth(), getHeight());
        int index = 0;
        for (var tile : tiles) {
            index++;
            var b = bounds(tile);
            if (b.w < 1 || b.h < 1 || b.x + b.w < 0 || b.y + b.h < 0 || b.x > getWidth() || b.y > getHeight()) {
                continue;
            }
            g.save();
            g.translate(b.x, b.y);
            paintTile(g, tile, b.w, b.h, index);
            g.restore();
        }
        outline();
    }

    private record Box(double x, double y, double w, double h) {}

    private Box bounds(Treemap.Tile tile) {
        double inset = Treemap.GUTTER * zoom;
        return new Box(tile.x() * zoom + dx + inset, tile.y() * zoom + dy + inset,
                tile.width() * zoom - 2 * inset, tile.height() * zoom - 2 * inset);
    }

    private void outline() {
        var g = highlights.getGraphicsContext2D();
        g.clearRect(0, 0, getWidth(), getHeight());
        for (var t : tiles) {
            boolean active = selected != null && t.entry() == selected;
            if (!active && hover != t) {
                continue;
            }
            var b = bounds(t);
            if (b.w < 4 || b.h < 4) {
                continue;
            }
            g.setStroke(web("#f2fff9", active ? 1 : .6));
            g.setLineWidth(active ? 2.2 : 1.4);
            g.strokeRoundRect(b.x + 1, b.y + 1, b.w - 2, b.h - 2, 20, 20);
        }
    }

    private String name(Treemap.Tile t) {
        return t.entry() != null ? singleLine(t.entry().component()) : "Other items (" + t.others() + ")";
    }

    private void paintTile(GraphicsContext g, Treemap.Tile tile, double w, double h, int seed) {
        var e = tile.entry();
        var tone = web(e == null ? "#91a4ad" : hue.apply(e));
        var dark = web("#0f171b");
        double r = min(11, min(w, h) / 2);
        g.beginPath();
        g.moveTo(r, 0);
        g.lineTo(w - r, 0);
        g.quadraticCurveTo(w, 0, w, r);
        g.lineTo(w, h - r);
        g.quadraticCurveTo(w, h, w - r, h);
        g.lineTo(r, h);
        g.quadraticCurveTo(0, h, 0, h - r);
        g.lineTo(0, r);
        g.quadraticCurveTo(0, 0, r, 0);
        g.closePath();
        g.clip();
        var saturated = tone.deriveColor(0, 1.55, .91, 1);
        g.setFill(new LinearGradient(0, .12, 1, .85, true, CycleMethod.NO_CYCLE,
                new Stop(0, dark.interpolate(saturated, .41)),
                new Stop(1, dark.interpolate(saturated, .78))));
        g.fillRect(0, 0, w, h);
        if (w > 36 && h > 32) {
            double extent = max(w, h);
            double centerX = w * (.78 + .13 * sin(seed * 6.92));
            double centerY = h * (.56 + .25 * cos(seed * 3.86));
            Art.contours(g, centerX, centerY, extent * 1.28, max(8, extent / 36), seed * 1.71,
                    tone.deriveColor(0, 1, 1, .34), .82);
            g.setFill(new LinearGradient(0, 0, .83, .44, true, CycleMethod.NO_CYCLE,
                    new Stop(0, dark.interpolate(saturated, .4)), new Stop(.58, dark.interpolate(saturated, .43)
                            .deriveColor(0, 1, 1, .67)),
                    new Stop(1, Color.TRANSPARENT)));
            g.fillRect(0, 0, w, h);
        }
        g.setStroke(tone.deriveColor(0, 1, 1, .6));
        g.setLineWidth(1.3);
        g.strokeRoundRect(.5, .5, w - 1, h - 1, 2 * r, 2 * r);
        if (w < 42 || h < 21) {
            return;
        }
        boolean large = w >= 190 && h >= 125;
        boolean medium = w >= 105 && h >= 70;
        double pad = large ? 20 : medium ? 13 : 7;
        double font = large ? 20 : medium ? 16 : 12;
        double y = pad;
        g.setTextBaseline(VPos.TOP);
        if (large && e != null) {
            g.save();
            g.translate(pad - 2, pad - 2);
            g.scale(1.13, 1.13);
            g.beginPath();
            g.appendSVGPath((e.folder() ? Icon.FOLDER : Icon.FILE).path);
            g.setFill(tone.deriveColor(0, 1, 1, .25));
            g.fill();
            g.setStroke(tone.interpolate(Color.WHITE, .35));
            g.setLineWidth(1.65);
            g.stroke();
            g.restore();
            y += 34;
        }
        g.setFill(web("#fafdf8"));
        g.setFont(Font.font("System", FontWeight.BOLD, font));
        text(g, name(tile), pad, y, w - 2 * pad);
        y += font + 5;
        g.setFill(web("#effaf6", .94));
        g.setFont(Font.font("System", FontWeight.NORMAL, large ? 15 : medium ? 13 : 11));
        if (y + 16 <= h) {
            text(g, tileSize(tile), pad, y, w - 2 * pad);
        }
        if (time && e != null && w >= 105 && y + 36 <= h) {
            text(g, date(e.modified()), pad, y + 20, w - 2 * pad);
        }
    }

    private String tileSize(Treemap.Tile tile) {
        return tile.entry() == null ? size(tile.bytes()) : amount(scan, tile.entry());
    }

    private void text(GraphicsContext g, String value, double x, double y, double max) {
        measure.setFont(g.getFont());
        measure.setText(value);
        if (measure.getLayoutBounds().getWidth() > max) {
            int low = 0;
            int high = value.codePointCount(0, value.length());
            while (low + 1 < high) {
                int mid = (low + high) / 2;
                measure.setText(value.substring(0, value.offsetByCodePoints(0, mid)) + "…");
                if (measure.getLayoutBounds().getWidth() <= max) {
                    low = mid;
                } else {
                    high = mid;
                }
            }
            value = value.substring(0, value.offsetByCodePoints(0, low)) + "…";
        }
        g.fillText(value, x, y);
    }
}
