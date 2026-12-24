package footprint.desktop;

import footprint.core.Category;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.util.Optional;

final class FilterDialog {
    private FilterDialog() {
    }

    static Optional<Filter> choose(Window window, Filter current) {
        var dialog = new Dialog<Filter>();
        dialog.initOwner(window);
        dialog.setTitle("Filter this scan");
        var types = options(Category.values(), current.category(), "All types");
        var sizes = options(Filter.Minimum.values(), current.minimum(), null);
        sizes.setId("size-filter");
        var ages = options(Filter.Age.values(), current.age(), "Any date");
        var pane = dialog.getDialogPane();
        pane.setContent(new VBox(9, new Label("File type"), types,
                new Label("Size on disk"), sizes,
                new Label("Last modified"), ages));
        var reset = new ButtonType("Reset", ButtonBar.ButtonData.LEFT);
        pane.getButtonTypes().addAll(reset, ButtonType.CANCEL, ButtonType.APPLY);
        dialog.setResultConverter(button -> {
            if (button == reset) {
                return Filter.ALL;
            }
            if (button != ButtonType.APPLY) {
                return null;
            }
            return new Filter(types.getValue().value(), sizes.getValue().value(), ages.getValue().value());
        });
        return dialog.showAndWait();
    }

    private record Choice<T>(T value, String label) {
        @Override
        public String toString() {
            return label;
        }
    }

    private static <T> ChoiceBox<Choice<T>> options(T[] values, T current, String any) {
        var choices = new ChoiceBox<Choice<T>>();
        if (any != null) {
            choices.getItems().add(new Choice<>(null, any));
        }
        for (T value : values) {
            choices.getItems().add(new Choice<>(value, value.toString()));
        }
        choices.getItems().stream().filter(choice -> choice.value() == current).findFirst()
                .ifPresent(choices::setValue);
        choices.setMaxWidth(Double.MAX_VALUE);
        return choices;
    }
}
