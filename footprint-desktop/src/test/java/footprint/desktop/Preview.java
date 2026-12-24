package footprint.desktop;

import footprint.core.Entry;
import javafx.animation.PauseTransition;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ChoiceBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.PickResult;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.Queue;
import java.util.function.BooleanSupplier;

/** JavaFX smoke test. Generated fixtures only. Screenshots require an explicit output directory. */
public final class Preview extends Application {
    private String copied; // In-memory clipboard for the preview
    private Path workspace; // Generated scan fixtures
    final FootprintApp app = new FootprintApp(text -> {
        copied = text;
        return true;
    });

    private final Queue<Runnable> steps = new ArrayDeque<>(); // Actions run on the JavaFX thread
    private Stage stage; // Window under test

    private static volatile Throwable failure; // Failure to propagate after JavaFX exits
    private static volatile boolean completed; // Guards against closing the window early

    private final PauseTransition wait = new PauseTransition(Duration.millis(120)); // Delay between UI steps
    private long deadline; // Timeout for the current condition

    public static void main(String[] args) {
        launch(args);
        if (failure != null) {
            throw new AssertionError(failure);
        }
        if (!completed) {
            throw new AssertionError("Preview closed before all checks completed");
        }
    }

    private static void complete() {
        completed = true;
        Platform.exit();
    }

    @Override
    public void start(Stage window) throws IOException {
        Thread.currentThread().setUncaughtExceptionHandler((thread, t) -> fail(t));
        stage = window;
        if (getParameters().getRaw().contains("--icon")) {
            PreviewAssets.exportIcon();
            complete();
            return;
        }
        app.start(stage);
        // The preview sends its own mouse events. A real pointer can replace the map tooltip mid-check.
        stage.getScene().getRoot().setMouseTransparent(true);
        workspace = Files.createTempDirectory(Path.of("footprint-desktop/target").toRealPath(), "preview-");
        var fixture = Files.createDirectory(workspace.resolve("Family photos, receipts and travel documents from 2025"));
        // Use files large enough to have a separate allocation on NTFS.
        Files.write(fixture.resolve("A.txt"), new byte[128 * 1024]);
        var wide = Files.createDirectory(workspace.resolve("Wide"));
        // The extra folders push Time past the background grouping threshold.
        var data = new byte[64 * 1024];
        for (int i = 0; i < 1024; i++) {
            Files.write(wide.resolve(i + ".txt"), data);
        }
        for (int i = 1; i <= 10; i++) {
            var folder = Files.createDirectory(wide.resolve("Group-" + i));
            Files.write(folder.resolve("child.txt"), new byte[i == 9 ? 8192 : 32 * 1024]);
        }
        boolean checkLinks = !System.getProperty("os.name").startsWith("Windows");
        boolean apfs = Files.getFileStore(fixture).type().equals("apfs");
        if (checkLinks) {
            Files.createSymbolicLink(fixture.resolve("alias"), Path.of("A.txt"));
            Files.createSymbolicLink(wide.resolve("ignored-link"), Path.of("Group-9"));
        }
        NavigationChecks.demoNavigation(this);
        if (apfs) {
            ScanChecks.sparseFixture(this, workspace);
        }
        ScanChecks.rescan(this, fixture, checkLinks);
        NavigationChecks.browseIndex(this, wide, checkLinks);
        ScanChecks.visibleItems(this, workspace);
        if (checkLinks) {
            ScanChecks.partialCoverage(this, workspace);
        }
        steps.add(Preview::complete);
        wait.setOnFinished(event -> next());
        wait.play();
    }

    void step(Runnable action) {
        steps.add(action);
    }

    void scan(Path folder) {
        step(() -> app.scan(folder));
    }

    Scene scene() {
        return stage.getScene();
    }

    Node lookup(String selector) {
        return scene().lookup(selector);
    }

    TextField search() {
        return (TextField) lookup(".search");
    }

    void submitSearch(String text) {
        var field = search();
        field.setText(text);
        field.fireEvent(new javafx.event.ActionEvent());
    }

    void filterAtLeastOneGB() {
        step(() -> Platform.runLater(() -> {
            Platform.runLater(() -> {
                var dialog = Window.getWindows().stream().map(Window::getScene)
                        .filter(scene -> scene.lookup("#size-filter") != null).findFirst().orElseThrow();
                var sizes = (ChoiceBox<?>) dialog.lookup("#size-filter");
                sizes.getSelectionModel().selectLast();
                ((Button) ((DialogPane) dialog.getRoot()).lookupButton(ButtonType.APPLY)).fire();
            });
            click("filters");
        }));
    }

    ListView<?> files() {
        return (ListView<?>) lookup("#files");
    }

    void selectFirstWithDown(ListView<?> list) {
        list.requestFocus();
        scene().getFocusOwner().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.DOWN,
                false, false, false, false));
        if (list.getSelectionModel().getSelectedIndex() != 0) {
            throw new AssertionError("Down should select the first row in an unselected list");
        }
    }

    void compactWindow() {
        stage.setWidth(1060);
        stage.setHeight(700);
    }

    void escape() {
        Node focus = scene().getFocusOwner();
        if (focus == null) {
            focus = scene().getRoot();
        }
        focus.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE,
                false, false, false, false));
    }

    Button typeButton(String type) {
        return scene().getRoot().lookupAll(".type").stream()
                .filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> button.getAccessibleText().startsWith(type + " "))
                .findFirst().orElseThrow();
    }

    void checkNoSelection() {
        checkLabel("No selection");
        if (present("copy-name") || present("copy-path") || present("reveal") || present("explore")) {
            throw new AssertionError("Selection actions are still active");
        }
        var list = files();
        if (list != null && !list.getSelectionModel().isEmpty()) {
            throw new AssertionError("A row is still selected");
        }
        copyShortcut(list != null ? list : lookup("#rescan"), false);
        var folder = lookup(".folder.current");
        if (folder != null) {
            copyShortcut(folder, true);
        }
        if (copied != null) {
            throw new AssertionError("Copy still targets an old selection");
        }
    }

    void copyShortcut(Node target, boolean nameOnly) {
        shortcut(target, KeyCode.C, nameOnly);
    }

    void shortcut(Node target, KeyCode key, boolean shift) {
        boolean mac = System.getProperty("os.name").startsWith("Mac");
        target.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", key, shift, !mac, false, mac));
    }

    String firstFileName() {
        var list = files();
        return ((Entry) list.getItems().getFirst()).name();
    }

    Node fileCell(int index) {
        return lookup("#files").lookupAll(".list-cell").stream()
                .filter(node -> node instanceof ListCell<?> cell && cell.getIndex() == index && !cell.isEmpty())
                .findFirst().orElseThrow();
    }

    void menu(Node node, String action) {
        var scene = node.localToScene(12, 12);
        var screen = node.localToScreen(12, 12);
        node.fireEvent(new ContextMenuEvent(ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                scene.getX(), scene.getY(), screen.getX(), screen.getY(), false,
                new PickResult(node, scene.getX(), scene.getY())));
        var popup = Window.getWindows().stream().filter(ContextMenu.class::isInstance)
                .map(ContextMenu.class::cast).findFirst()
                .orElseThrow(() -> new AssertionError("Missing item menu"));
        PreviewAssets.capture(popup.getScene(), "menu");
        popup.getItems().stream().filter(item -> action.equals(item.getText())).findFirst().orElseThrow().fire();
        popup.hide();
    }

    void checkClearSelection() {
        var list = files();
        if (list.getSelectionModel().isEmpty()) {
            throw new AssertionError("Expected a selected row");
        }
        click("clear-selection");
        click("time");
        checkLabel("No selection");
        click("space");
        checkNoSelection();
        selectFirstWithDown(list);
        if (!present("copy-name")) {
            throw new AssertionError("Could not reselect a file");
        }
    }

    void expectCopy(String text) {
        if (!Objects.equals(text, copied)) {
            throw new AssertionError("Wrong clipboard text for " + text + ", got " + copied);
        }
        copied = null;
    }

    void checkFileList(String expected) {
        var list = files();
        if (list.getItems().size() != 1 || !((Entry) list.getItems().getFirst()).name().equals(expected)) {
            throw new AssertionError("Navigation did not preserve the scanned file");
        }
    }

    void checkReport(String id, String expected, String pathOrDetail, String unexpected) {
        // A modal dialog must be opened outside the animation callback.
        steps.add(() -> Platform.runLater(() -> {
            Platform.runLater(() -> {
                var dialog = Window.getWindows().stream().filter(w -> w.getScene().lookup(".text-area") != null)
                        .findFirst().orElseThrow(() -> new AssertionError("Missing " + id + " dialog"));
                var text = ((TextArea) dialog.getScene().lookup(".text-area")).getText();
                dialog.hide();
                if (!text.contains(expected) || !text.contains(pathOrDetail) || text.contains(unexpected)) {
                    throw new AssertionError("Incorrect " + id + " details");
                }
            });
            click(id);
        }));
    }

    void until(BooleanSupplier ready) {
        // Capture the source line of the check while the steps are being registered.
        var timeout = new AssertionError("Timed out waiting for the UI");
        steps.add(() -> {
            if (ready.getAsBoolean()) {
                deadline = 0;
            } else if (deadline == 0) {
                deadline = System.nanoTime() + 10_000_000_000L;
            } else if (System.nanoTime() >= deadline) {
                capture("timeout");
                throw timeout;
            }
        });
    }

    private void next() {
        try {
            steps.element().run();
            if (deadline == 0) {
                steps.remove();
            }
            if (!steps.isEmpty()) {
                wait.playFromStart();
            }
        } catch (Throwable t) {
            fail(t);
        }
    }

    private void fail(Throwable t) {
        if (failure == null) {
            failure = t;
        }
        Platform.exit();
    }

    boolean present(String id) {
        return lookup("#" + id) != null;
    }

    void click(String id) {
        ((Button) lookup("#" + id)).fire();
    }

    String folderSize() {
        return ((Label) lookup("#folder-size")).getText();
    }

    boolean hasLabel(String value) {
        return scene().getRoot().lookupAll(".label").stream()
                .anyMatch(node -> node instanceof Label l && value.equals(l.getText()));
    }

    void checkLabel(String value) {
        if (!hasLabel(value)) {
            throw new AssertionError("Missing label " + value);
        }
    }

    void capture(String name) {
        PreviewAssets.capture(stage.getScene(), name);
    }

    @Override
    public void stop() throws IOException {
        wait.stop();
        app.stop();
        if (workspace == null) {
            return;
        }
        Path denied = workspace.resolve("Partial/restricted");
        if (Files.isDirectory(denied, LinkOption.NOFOLLOW_LINKS)) {
            Files.setPosixFilePermissions(denied,
                    java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
        try (var generated = Files.walk(workspace)) {
            for (var path : generated.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }
}
