package footprint.desktop;

import footprint.core.Entry;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.shape.SVGPath;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static footprint.desktop.Ui.Icon.FILE;
import static footprint.desktop.Ui.Icon.FOLDER;
import static footprint.desktop.Ui.grow;
import static footprint.desktop.Ui.icon;
import static footprint.desktop.Ui.label;
import static footprint.desktop.Ui.paintIcon;
import static footprint.desktop.Ui.row;
import static footprint.desktop.Ui.singleLine;
import static footprint.desktop.Ui.tooltip;

/** JavaFX reuses these cells while scrolling. Bind one layout per visible row. */
final class FileRow extends ListCell<Entry> {
    private final Label name = label("", "strong"); // Last path component
    private final Label subtitle = label("", "small"); // Item type in a group, relative path elsewhere
    private final Label date = label("", "muted"); // Last modification
    private final Label size = label("", "strong"); // Allocated space
    private final SVGPath symbol = new SVGPath(); // File or folder icon
    private final HBox line = row(10, icon(symbol, 18), grow(new VBox(3, name, subtitle)), date, size); // Reused row

    private final Function<Entry, String> color; // Icon color for the current tab
    private final Function<Entry, String> displaySize; // Marks partial folder totals
    private final Supplier<ExplorerState> view; // JavaFX reuses cells across tabs

    FileRow(Consumer<Entry> enter, Function<Entry, String> color, Function<Entry, String> displaySize,
            Supplier<ExplorerState> view) {
        this.color = color;
        this.displaySize = displaySize;
        this.view = view;
        date.setMinWidth(Region.USE_PREF_SIZE);
        size.setMinWidth(Region.USE_PREF_SIZE);
        line.prefWidthProperty().bind(widthProperty().subtract(32));
        setOnMouseClicked(event -> {
            if (!isEmpty() && event.getButton() == MouseButton.PRIMARY && !event.isControlDown()
                    && event.getClickCount() == 2) {
                enter.accept(getItem());
            }
        });
    }

    @Override
    protected void updateItem(Entry item, boolean empty) {
        super.updateItem(item, empty);
        if (empty || item == null) {
            setGraphic(null);
            setAccessibleText(null);
            return;
        }
        var state = view.get();
        var path = singleLine(item.path());
        name.setText(singleLine(item.component()));
        subtitle.setText(state.grouped() ? description(item) : path);
        tooltip(name, path);
        date.setText(state.mode().modified(item.modified()));
        size.setText(displaySize.apply(item));
        paintIcon(symbol, item.folder() ? FOLDER : FILE, color.apply(item));
        setAccessibleText(path + " " + size.getText() + " Modified " + date.getText());
        setGraphic(line);
    }

    private static String description(Entry item) {
        return item.folder() ? "Folder  ·  " + Ui.count(item.files()) : item.category().toString();
    }
}
