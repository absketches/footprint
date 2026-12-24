package footprint.desktop;

import footprint.core.Category;
import footprint.core.Entry;
import footprint.core.Scan;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.SVGPath;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import static footprint.core.Scan.ROOT;
import static footprint.desktop.Ui.Icon.DOWN;
import static footprint.desktop.Ui.Icon.FOLDER;
import static footprint.desktop.Ui.Icon.RIGHT;
import static footprint.desktop.Ui.PALETTE;
import static footprint.desktop.Ui.SOFT;
import static footprint.desktop.Ui.amount;
import static footprint.desktop.Ui.button;
import static footprint.desktop.Ui.count;
import static footprint.desktop.Ui.grow;
import static footprint.desktop.Ui.icon;
import static footprint.desktop.Ui.label;
import static footprint.desktop.Ui.paintIcon;
import static footprint.desktop.Ui.row;
import static footprint.desktop.Ui.rule;
import static footprint.desktop.Ui.singleLine;
import static footprint.desktop.Ui.size;
import static footprint.desktop.Ui.tooltip;

/** Folder controls live for the current directory, across both tabs. */
record Sidebar(Scan scan, Path scope, Function<Entry, String> color, Consumer<Path> navigate,
        ItemActions actions) {

    private static final int VISIBLE_ROWS = 9; // Switch to a scrolling list above this count

    Runnable folders(VBox side) {
        if (!scan.total().visible()) {
            return () -> {
            };
        }
        var children = scan.folders(scope);
        boolean scrollable = children.size() > VISIBLE_ROWS;
        var rows = new ArrayList<FolderRow>();
        rows.add(folderRow(scan.total(), 0));
        var parent = scan.get(scope);
        if (!scope.equals(ROOT) && parent.visible()) {
            rows.add(folderRow(parent, 1));
        }
        int indent = scope.equals(ROOT) ? 1 : 2;
        var list = scrollable ? folderList(children, indent) : null;
        if (!scrollable) {
            children.forEach(entry -> rows.add(folderRow(entry, indent)));
        }
        var folders = new VBox(2);
        folders.getChildren().addAll(rows);
        if (list != null) {
            folders.getChildren().add(list);
        }
        side.getChildren().addAll(label(scrollable ? "Folders  ·  " + children.size() : "Folders", "eyebrow"),
                folders);
        return () -> {
            rows.forEach(FolderRow::refreshColor);
            if (list != null) {
                list.refresh();
            }
        };
    }

    // Keep each button in the scene so activating a type with Space preserves keyboard focus.
    static Consumer<Category> types(VBox side, Scan scan, Consumer<Category> select) {
        side.getChildren().addAll(rule(false), label("File types", "eyebrow"));
        var buttons = new EnumMap<Category, Button>(Category.class);
        var types = new VBox(4);
        var bar = row(2);
        bar.setMinHeight(7);
        bar.setMaxHeight(7);
        bar.setMouseTransparent(true);
        var totals = scan.totals();
        for (var category : totals.keySet()) {
            var color = PALETTE.get(category.ordinal());
            var bytes = totals.get(category);
            var segment = new Region();
            segment.setStyle("-fx-background-color:" + color + "; -fx-background-radius:2;");
            segment.setPrefWidth(Math.max(1, 180.0 * bytes / scan.total().allocatedBytes()));
            bar.getChildren().add(segment);
            var b = button("", null, "type", () -> select.accept(category));
            long missing = scan.unmeasured(category);
            var value = size(bytes) + (missing > 0 ? " (partial)" : "");
            if (missing > 0) {
                tooltip(b, "Size on disk unknown for " + count(missing));
            }
            var row = row(9, new Circle(4, Color.web(color)), grow(label(category.toString(), "")),
                    label(value, "muted"));
            b.setAccessibleText(category + " " + value);
            b.setGraphic(row);
            b.setMaxWidth(Double.MAX_VALUE);
            row.prefWidthProperty().bind(b.widthProperty().subtract(14));
            buttons.put(category, b);
            types.getChildren().add(b);
        }
        if (totals.isEmpty()) {
            types.getChildren().add(label("No visible files", "muted"));
        }
        side.getChildren().addAll(bar, types);
        return selected -> buttons.forEach((category, button) -> {
            button.getStyleClass().remove("current");
            if (selected == category) {
                button.getStyleClass().add("current");
            }
        });
    }

    private ListView<Entry> folderList(List<Entry> entries, int indent) {
        var view = new ListView<>(FXCollections.observableList(entries));
        view.setId("folder-list");
        view.getFocusModel().focus(-1);
        actions.attach(view);
        view.setAccessibleText("All " + entries.size() + " folders ordered by size");
        view.setFixedCellSize(35);
        view.setMinHeight(35 * VISIBLE_ROWS + 2);
        view.setPrefHeight(view.getMinHeight());
        view.setOnKeyPressed(event -> {
            var item = view.getSelectionModel().getSelectedItem();
            if (event.getCode() == KeyCode.ENTER && item != null) {
                navigate.accept(item.path());
            }
        });
        view.setCellFactory(list -> new ListCell<>() {
            private final FolderRow button = new FolderRow(indent); // Reused as the user scrolls
            {
                button.prefWidthProperty().bind(widthProperty().subtract(2));
                button.setFocusTraversable(false);
            }

            @Override
            protected void updateItem(Entry item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setGraphic(null);
                    setAccessibleText(null);
                    return;
                }
                button.display(item);
                setAccessibleText(button.getAccessibleText());
                setGraphic(button);
            }
        });
        return view;
    }

    private FolderRow folderRow(Entry entry, int indent) {
        var button = new FolderRow(indent);
        button.display(entry);
        return button;
    }

    private final class FolderRow extends Button {
        private final Label title = grow(label("", "")); // Folder name within the current branch
        private final Label value = label("", "muted"); // Size including descendants
        private final SVGPath arrow = new SVGPath(); // Indicates the open folder
        private final SVGPath folder = new SVGPath(); // Icon tinted for the active tab
        private Entry item; // Current target when the row is reused

        FolderRow(int indent) {
            getStyleClass().add("folder");
            setPadding(new Insets(7, 7, 7, 5 + indent * 12));
            title.setMinWidth(0);
            value.setMinWidth(Region.USE_PREF_SIZE);
            var line = row(7, icon(arrow, 10), icon(folder, 17), title, value);
            line.prefWidthProperty().bind(widthProperty().subtract(15 + indent * 12));
            setGraphic(line);
            setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            setMaxWidth(Double.MAX_VALUE);
            setOnAction(event -> navigate.accept(item.path()));
            actions.attach(this, () -> item);
        }

        void display(Entry entry) {
            item = entry;
            boolean expanded = entry.path().equals(scope);
            title.setText(singleLine(entry.path().equals(ROOT) ? scan.root().getFileName() : entry.component()));
            value.setText(amount(scan, entry));
            setAccessibleText(title.getText() + " " + value.getText());
            tooltip(this, title.getText() + "   ·   " + count(entry.files()));
            paintIcon(arrow, expanded ? DOWN : RIGHT, SOFT);
            refreshColor();
            getStyleClass().remove("current");
            if (expanded) {
                getStyleClass().add("current");
            }
        }

        void refreshColor() {
            paintIcon(folder, FOLDER, color.apply(item));
        }
    }
}
