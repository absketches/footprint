package footprint.desktop;

import footprint.core.Entry;
import footprint.core.ItemPaths;
import footprint.core.MetadataScanner;
import footprint.core.Scan;
import javafx.animation.PauseTransition;
import javafx.concurrent.Task;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextInputControl;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.function.Supplier;

import static footprint.desktop.Ui.Icon.COPY;
import static footprint.desktop.Ui.Icon.REVEAL;
import static footprint.desktop.Ui.MINT;
import static footprint.desktop.Ui.SOFT;
import static footprint.desktop.Ui.button;
import static footprint.desktop.Ui.grow;
import static footprint.desktop.Ui.icon;
import static footprint.desktop.Ui.label;
import static footprint.desktop.Ui.row;
import static footprint.desktop.Ui.tooltip;
import static javafx.scene.input.KeyCombination.SHIFT_DOWN;
import static javafx.scene.input.KeyCombination.SHORTCUT_DOWN;

/** The same item actions are available from Details, the map and indexed rows. */
final class ItemActions {
    private enum Copy {
        PATH("Copy path", "Copy full path", new KeyCodeCombination(KeyCode.C, SHORTCUT_DOWN)),
        NAME("Copy name", "Copy name", new KeyCodeCombination(KeyCode.C, SHORTCUT_DOWN, SHIFT_DOWN));

        final String label; // Compact button text
        final String description; // Full context menu text
        final KeyCombination shortcut; // Platform copy shortcut

        Copy(String label, String description, KeyCombination shortcut) {
            this.label = label;
            this.description = description;
            this.shortcut = shortcut;
        }
    }

    private static final String REVEAL_LABEL = switch (System.getProperty("os.name")) {
        case String os when os.startsWith("Mac") -> "Show in Finder";
        case String os when os.startsWith("Windows") -> "Show in Explorer";
        default -> "Show in folder";
    };

    private final FootprintApp app; // Clipboard and status messages
    private final Scan scan; // Resolves entries against the selected root
    private final Label feedback = label("", "copy-feedback"); // Copy confirmation in the status bar
    private final PauseTransition clear = new PauseTransition(Duration.seconds(2)); // Copy feedback timeout
    private Task<Boolean> revealing; // Current file manager request

    ItemActions(FootprintApp app, Scan scan) {
        this.app = app;
        this.scan = scan;
        clear.setOnFinished(event -> feedback.setText(""));
    }

    Label feedback() {
        return feedback;
    }

    Button revealButton(Entry item) {
        var reveal = button(REVEAL_LABEL, REVEAL, "link", () -> reveal(item));
        reveal.setId("reveal");
        return reveal;
    }

    HBox copyButtons(ItemPaths paths) {
        var buttons = row(6);
        if (paths.local()) {
            buttons.getChildren().add(copyButton(paths.fullPath(), Copy.PATH));
        }
        buttons.getChildren().add(copyButton(paths.name(), Copy.NAME));
        return buttons;
    }

    private Button copyButton(Path source, Copy action) {
        var button = button(action.label, COPY, "copy", () -> copy(source, action));
        button.setId(action == Copy.NAME ? "copy-name" : "copy-path");
        button.setDisable(source == null);
        tooltip(button, button.isDisabled() ? "This name cannot be copied losslessly."
                : action.description + "   " + action.shortcut.getDisplayText());
        return grow(button);
    }

    private MenuItem copyOption(Path source, Copy action) {
        var option = new MenuItem(action.description, icon(COPY, 16, SOFT));
        option.setDisable(source == null);
        option.setOnAction(event -> copy(source, action));
        return option;
    }

    private void copy(Path source, Copy action) {
        if (source == null) {
            app.message("Copy unavailable", "This path cannot be represented faithfully on the clipboard.");
            return;
        }
        if (!app.writeClipboard(source.toString())) {
            app.message("Copy failed", "The system clipboard is unavailable. Try copying again.");
            return;
        }
        feedback.setText(action == Copy.NAME ? "Name copied" : "Path copied");
        clear.playFromStart();
    }

    void shortcut(KeyEvent event, Entry details) {
        // A focused list owns its selection, even when Details shows a different item.
        Entry item = switch (event.getTarget()) {
            case TextInputControl ignored -> null;
            case ListView<?> list -> list.getSelectionModel().getSelectedItem() instanceof Entry row ? row : null;
            default -> details;
        };
        if (item == null) {
            return;
        }
        if (Copy.NAME.shortcut.match(event)) {
            copy(ItemPaths.of(scan, item).name(), Copy.NAME);
        } else if (Copy.PATH.shortcut.match(event)) {
            var paths = ItemPaths.of(scan, item);
            if (!paths.local()) {
                return;
            }
            copy(paths.fullPath(), Copy.PATH);
        } else {
            return;
        }
        event.consume();
    }

    void attach(Node node, Entry item) {
        attach(node, () -> item);
    }

    void attach(Node node, Supplier<Entry> current) {
        node.setOnContextMenuRequested(event -> show(node, event, current.get()));
    }

    // Resolve the cell at request time. ListView recycles its cells while scrolling.
    void attach(ListView<Entry> list) {
        list.setOnContextMenuRequested(event -> {
            if (!event.isKeyboardTrigger()) {
                Node node = event.getPickResult().getIntersectedNode();
                while (node != null && !(node instanceof ListCell<?>)) {
                    node = node.getParent();
                }
                if (!(node instanceof ListCell<?> cell) || cell.getListView() != list || cell.isEmpty()) {
                    return;
                }
                list.getSelectionModel().clearAndSelect(cell.getIndex());
            }
            var selected = list.getSelectionModel().getSelectedItem();
            if (selected != null) {
                show(list, event, selected);
            }
        });
    }

    void show(Node anchor, ContextMenuEvent event, Entry item) {
        // Capture the requested entry even if the selection changes while the menu is open.
        var menu = new ContextMenu();
        menu.getStyleClass().add("item-actions");
        var paths = ItemPaths.of(scan, item);
        if (paths.fullPath() != null) {
            var reveal = new MenuItem(REVEAL_LABEL, icon(REVEAL, 16, MINT));
            reveal.setOnAction(e -> reveal(item));
            menu.getItems().addAll(reveal, new SeparatorMenuItem());
        }
        if (paths.local()) {
            menu.getItems().add(copyOption(paths.fullPath(), Copy.PATH));
        }
        menu.getItems().add(copyOption(paths.name(), Copy.NAME));
        menu.show(anchor, event.getScreenX(), event.getScreenY());
        event.consume();
    }

    void dispose() {
        clear.stop();
        if (revealing != null) {
            revealing.cancel(true);
        }
        revealing = null;
    }

    private void reveal(Entry item) {
        if (revealing != null) {
            revealing.cancel(true);
        }
        var task = new Task<Boolean>() {
            @Override
            protected Boolean call() throws IOException, InterruptedException {
                var target = MetadataScanner.location(scan, item);
                return !isCancelled() && showInFileManager(target);
            }
        };
        revealing = task;
        task.setOnSucceeded(event -> finishReveal(task));
        task.setOnFailed(event -> finishReveal(task));
        Thread.startVirtualThread(task);
    }

    private void finishReveal(Task<Boolean> task) {
        if (revealing != task) {
            return;
        }
        revealing = null;
        if (!Boolean.TRUE.equals(task.getValue())) {
            app.message("Location unavailable", "The path may have changed, or your file manager is unavailable.");
        }
    }

    private static boolean showInFileManager(Path target) throws IOException, InterruptedException {
        String os = System.getProperty("os.name");
        ProcessBuilder command;
        if (os.startsWith("Mac")) {
            command = new ProcessBuilder("/usr/bin/open", "-R", target.toString());
        } else if (os.startsWith("Windows")) {
            var windows = System.getenv("SystemRoot");
            if (windows == null || !Path.of(windows).isAbsolute()) {
                return false;
            }
            command = new ProcessBuilder(Path.of(windows, "explorer.exe").toString(), "/select,",
                    target.toString());
        } else if (os.startsWith("Linux")) {
            // Open the directory only. Never pass a file to a default content handler.
            Path folder = target.getParent();
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
                return false;
            }
            command = new ProcessBuilder("/usr/bin/xdg-open", folder.toString());
        } else {
            return false;
        }
        var process = command.redirectError(ProcessBuilder.Redirect.DISCARD)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        // Explorer may hand off immediately. xdg-open can stay alive with the file manager.
        if (os.startsWith("Windows")) {
            return true;
        }
        if (process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
            return process.exitValue() == 0;
        }
        return os.startsWith("Linux");
    }
}
