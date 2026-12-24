package footprint.desktop;

import footprint.core.Entry;
import footprint.core.Scan;
import javafx.css.PseudoClass;
import javafx.geometry.Orientation;
import javafx.scene.AccessibleRole;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Pane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.SVGPath;

import java.util.List;
import java.util.function.Consumer;

/** Equal-sized tiles for one age group. Only the rows in the viewport need controls. */
final class TimeTiles extends ScrollPane {
    private static final int MIN_WIDTH = 180; // Space for the local date and time
    private static final int HEIGHT = 106; // All tiles have the same height
    private static final int GAP = 9; // Horizontal and vertical spacing
    private static final int STRIDE = HEIGHT + GAP; // Distance between row origins
    private static final PseudoClass SELECTED = PseudoClass.getPseudoClass("selected");

    private final List<Entry> items; // Already ordered by modification time
    private final String accent; // Color shared with the group heading
    private final Scan scan; // Partial size labels
    private final ItemActions actions; // Context menu for the current entry
    private final Consumer<Entry> select; // Updates Details and the copy target
    private final Consumer<Entry> enter; // Open a folder from the index
    private final Pane grid; // Full scroll extent with a small pool of reusable tiles
    private int selected = -1; // Position of the Explorer selection in this group
    private int columns; // Last laid-out width in tiles

    TimeTiles(TimeGroup group, Scan scan, ItemActions actions, Consumer<Entry> select,
            Consumer<Entry> enter, Runnable back) {
        items = group.items();
        accent = TimeView.color(group.age());
        this.scan = scan;
        this.actions = actions;
        this.select = select;
        this.enter = enter;
        setId("time-tiles");
        setStyle("-age-color: " + accent + ";");
        setAccessibleText(group.age() + ", oldest first");
        setFocusTraversable(true);
        setMinSize(0, 0);
        setFitToWidth(true);
        setHbarPolicy(ScrollBarPolicy.NEVER);
        grid = new Pane() {
            private double viewportHeight; // A shorter window can clip the selected row

            @Override
            public Orientation getContentBias() {
                return Orientation.HORIZONTAL;
            }

            @Override
            protected double computePrefHeight(double width) {
                return gridHeight(width);
            }

            @Override
            protected void layoutChildren() {
                // ScrollPane adjusts the scroll offset when resizing its content.
                // Reveal the selection after that adjustment, never on a normal scroll.
                var viewport = getViewportBounds();
                int next = columns(viewport.getWidth());
                if (columns != next || viewportHeight != viewport.getHeight()) {
                    columns = next;
                    viewportHeight = viewport.getHeight();
                    revealSelection();
                }
                updateTiles();
            }
        };
        grid.setMinWidth(0);
        setContent(grid);
        // ScrollPane publishes fresh bounds on every layout, even when the size is unchanged.
        viewportBoundsProperty().addListener((o, previous, current) -> {
            if (previous.getWidth() != current.getWidth() || previous.getHeight() != current.getHeight()) {
                grid.requestLayout();
            }
        });
        vvalueProperty().addListener(o -> grid.requestLayout());
        addEventFilter(KeyEvent.KEY_PRESSED, event -> navigate(event, back));
        setOnContextMenuRequested(event -> {
            if (event.isKeyboardTrigger() && selected >= 0) {
                actions.show(this, event, items.get(selected));
            }
        });
    }

    private static int columns(double width) {
        return Math.max(1, (int) ((width + GAP) / (MIN_WIDTH + GAP)));
    }

    private double gridHeight(double width) {
        return (double) Math.ceilDiv(items.size(), columns(width)) * STRIDE - GAP;
    }

    @Override
    public Orientation getContentBias() {
        return Orientation.HORIZONTAL;
    }

    @Override
    protected double computeMaxHeight(double width) {
        double contentWidth = width - snappedLeftInset() - snappedRightInset();
        return snappedTopInset() + gridHeight(contentWidth) + snappedBottomInset();
    }

    void selectionChanged(ExplorerState state) {
        selected = state.selectedRow(items);
        revealSelection();
        grid.requestLayout();
    }

    private void revealSelection() {
        if (selected < 0 || columns == 0) {
            return;
        }
        var viewport = getViewportBounds();
        double range = gridHeight(viewport.getWidth()) - viewport.getHeight();
        if (range <= 0) {
            return;
        }
        double top = (double) (selected / columns) * STRIDE;
        double offset = getVvalue() * range;
        if (top < offset) {
            setVvalue(top / range);
        } else if (top + HEIGHT > offset + viewport.getHeight()) {
            setVvalue((top + HEIGHT - viewport.getHeight()) / range);
        }
    }

    private void updateTiles() {
        var viewport = getViewportBounds();
        if (columns == 0 || viewport.getHeight() <= 0) {
            return;
        }
        double pitch = (viewport.getWidth() + GAP) / columns;
        double offset = getVvalue() * Math.max(0, gridHeight(viewport.getWidth()) - viewport.getHeight());
        int first = (int) (offset / STRIDE);
        int rows = (int) Math.ceil(viewport.getHeight() / STRIDE) + 1;
        var tiles = grid.getChildren();
        int count = Math.min(items.size(), rows * columns);
        while (tiles.size() < count) {
            tiles.add(new Tile());
        }
        for (int i = 0; i < tiles.size(); i++) {
            var tile = (Tile) tiles.get(i);
            int index = first * columns + i;
            tile.setVisible(i < count && index < items.size());
            tile.pseudoClassStateChanged(SELECTED, tile.isVisible() && index == selected);
            if (tile.isVisible()) {
                tile.display(items.get(index));
                tile.resizeRelocate((i % columns) * pitch, (double) (index / columns) * STRIDE,
                        pitch - GAP, HEIGHT);
            }
        }
    }

    private void navigate(KeyEvent event, Runnable back) {
        if (event.isShortcutDown() || event.isAltDown()) {
            return;
        }
        int page = columns * Math.max(1, (int) (getViewportBounds().getHeight() / STRIDE));
        int target;
        switch (event.getCode()) {
            case ENTER -> {
                if (selected >= 0) {
                    enter.accept(items.get(selected));
                }
                event.consume();
                return;
            }
            case BACK_SPACE -> {
                back.run();
                event.consume();
                return;
            }
            case HOME -> target = 0;
            case END -> target = items.size() - 1;
            case LEFT -> target = selected - 1;
            case RIGHT -> target = selected + 1;
            case UP -> target = selected - columns;
            case DOWN -> target = selected < 0 ? 0 : selected + columns;
            case PAGE_UP -> target = selected - page;
            case PAGE_DOWN -> target = selected + page;
            default -> {
                return;
            }
        }
        event.consume();
        int index = Math.clamp(target, 0, items.size() - 1);
        if (index == selected) {
            revealSelection();
        } else {
            select.accept(items.get(index));
        }
    }

    private final class Tile extends VBox {
        private final Label name = Ui.label("", "tile-name"); // Last path component
        private final Label date = Ui.label("", "tile-date"); // Local time to the second
        private final Label size = Ui.label("", "strong"); // Size on disk
        private final SVGPath symbol = new SVGPath(); // Folder or file
        private Entry item; // Updated when the tile scrolls into a different row

        Tile() {
            super(6);
            setManaged(false);
            setAccessibleRole(AccessibleRole.LIST_ITEM);
            getStyleClass().add("time-tile");
            getChildren().addAll(Ui.row(6, Ui.icon(symbol, 20), Ui.spacer(), size), name, date);
            setOnMouseClicked(event -> {
                if (event.getButton() == MouseButton.PRIMARY && !event.isControlDown() && event.isStillSincePress()) {
                    var target = item;
                    TimeTiles.this.requestFocus();
                    select.accept(target);
                    if (event.getClickCount() == 2) {
                        enter.accept(target);
                    }
                }
            });
            setOnContextMenuRequested(event -> {
                var target = item;
                TimeTiles.this.requestFocus();
                select.accept(target);
                actions.show(this, event, target);
            });
        }

        void display(Entry entry) {
            if (item == entry) {
                return;
            }
            item = entry;
            name.setText(Ui.singleLine(entry.component()));
            Ui.tooltip(name, Ui.singleLine(entry.path()));
            date.setText(Ui.stamp(entry.modified()));
            size.setText(Ui.amount(scan, entry));
            Ui.paintIcon(symbol, entry.folder() ? Ui.Icon.FOLDER : Ui.Icon.FILE, accent);
            setAccessibleText(name.getText() + " " + size.getText() + " Modified " + date.getText());
        }
    }
}
