package footprint.desktop;

import footprint.desktop.Filter.Age;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;

import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import static footprint.desktop.Ui.Icon.RIGHT;
import static footprint.desktop.Ui.SOFT;
import static footprint.desktop.Ui.icon;
import static footprint.desktop.Ui.label;
import static footprint.desktop.Ui.row;
import static footprint.desktop.Ui.spacer;

/** The expanded heading stays in place when switching between tiles and rows. */
final class TimeView extends VBox {
    private final ToggleGroup headings = new ToggleGroup(); // One expanded group, or none
    private Region content; // Tiles or the shared file list below the expanded heading

    static String color(Age age) {
        return switch (age) {
            case MONTH -> Ui.MINT;
            case YEAR -> "#89b9ef";
            case FIVE_YEARS -> "#efb974";
            case OLDER -> "#df9992";
            case UNKNOWN -> "#98a6ac";
        };
    }

    TimeView(List<TimeGroup> groups, Age initial, Consumer<TimeView> changed) {
        setId("time-groups");
        setSpacing(5);
        for (var group : groups) {
            var header = heading(group);
            header.setUserData(group);
            header.setToggleGroup(headings);
            getChildren().add(header);
            if (group.age() == initial) {
                header.setSelected(true);
            }
        }
        // Arrow keys change the selected toggle without firing a button action.
        headings.selectedToggleProperty().addListener((o, previous, selected) -> changed.accept(this));
    }

    TimeGroup expanded() {
        var selected = headings.getSelectedToggle();
        return selected == null ? null : (TimeGroup) selected.getUserData();
    }

    Region content() {
        return content;
    }

    void show(Region next) {
        if (content != null) {
            getChildren().remove(content);
        }
        content = next;
        if (content != null) {
            VBox.setVgrow(content, Priority.ALWAYS);
            getChildren().add(getChildren().indexOf(headings.getSelectedToggle()) + 1, content);
        }
    }

    private static ToggleButton heading(TimeGroup group) {
        int count = group.items().size();
        String quantity = String.format(Locale.US, "%,d item", count) + (count == 1 ? "" : "s");
        var button = new ToggleButton();
        button.setId("age-" + group.age().name().toLowerCase(Locale.ROOT));
        button.getStyleClass().add("age-group");
        button.setAccessibleText(group.age() + ", " + quantity);
        if (group.age() == Age.UNKNOWN) {
            Ui.tooltip(button, "The modification date is missing or later than the scan.");
        }
        button.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        button.setMaxWidth(Double.MAX_VALUE);
        var arrow = icon(RIGHT, 14, SOFT);
        var line = row(10, arrow, new Circle(5, Color.web(color(group.age()))),
                label(group.age().toString(), "strong"), spacer(), label(quantity, "muted"));
        line.prefWidthProperty().bind(button.widthProperty().subtract(28));
        button.setGraphic(line);
        button.selectedProperty().addListener((o, old, selected) -> arrow.setRotate(selected ? 90 : 0));
        return button;
    }
}
