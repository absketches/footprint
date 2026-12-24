package footprint.desktop;

import footprint.core.Demo;
import footprint.core.MetadataScanner;
import footprint.core.Scan;
import footprint.core.ScanBudget;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.TextArea;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Pane;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;

import static footprint.desktop.Ui.Icon.COMPASS;
import static footprint.desktop.Ui.Icon.DRAG;
import static footprint.desktop.Ui.Icon.FOLDER;
import static footprint.desktop.Ui.Icon.SHIELD;
import static footprint.desktop.Ui.MINT;
import static footprint.desktop.Ui.SOFT;
import static footprint.desktop.Ui.brand;
import static footprint.desktop.Ui.button;
import static footprint.desktop.Ui.count;
import static footprint.desktop.Ui.icon;
import static footprint.desktop.Ui.label;
import static footprint.desktop.Ui.row;
import static footprint.desktop.Ui.spacer;

public final class FootprintApp extends Application {
    private final StackPane root = new StackPane(); // Hosts the active view and scan overlay
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("footprint-worker").daemon().factory()); // Run one scan at a time
    private Stage stage; // Owner of dialogs and folder chooser

    private Loading active; // Current scan and progress panel
    private Explorer explorer; // Last completed scan while refreshing
    private boolean smoke; // Packaged launch check
    private final MetadataScanner scanner = new MetadataScanner(); // Reused for each folder selection
    private final ClipboardWriter clipboard; // System clipboard or preview substitute

    private record Loading(Task<Scan> task, VBox panel) {}

    @FunctionalInterface
    interface ClipboardWriter {
        boolean write(String text);
    }

    public FootprintApp() {
        this(text -> {
            var content = new ClipboardContent();
            content.putString(text);
            return Clipboard.getSystemClipboard().setContent(content);
        });
    }

    FootprintApp(ClipboardWriter clipboard) {
        this.clipboard = clipboard;
    }

    boolean writeClipboard(String text) {
        try {
            return clipboard.write(text);
        } catch (IllegalStateException | SecurityException unavailable) {
            return false;
        }
    }

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        var scene = new Scene(root, 1340, 830);
        scene.getStylesheets().add(Objects.requireNonNull(getClass().getResource("styles.css")).toString());
        stage.setScene(scene);
        stage.setTitle("Footprint");
        stage.setMinWidth(1050);
        stage.setMinHeight(690);
        scene.setOnDragOver(event -> {
            if (event.getDragboard().hasFiles() && event.getDragboard().getFiles().size() == 1) {
                event.acceptTransferModes(TransferMode.COPY);
            }
            event.consume();
        });
        scene.setOnDragDropped(event -> {
            if (!event.getDragboard().hasFiles()) {
                return;
            }
            var files = event.getDragboard().getFiles();
            if (files.size() == 1) {
                scan(files.getFirst().toPath());
            }
            event.setDropCompleted(files.size() == 1);
            event.consume();
        });
        scene.getAccelerators().put(KeyCombination.keyCombination("Shortcut+O"), this::choose);
        scene.getAccelerators().put(KeyCombination.keyCombination("Shortcut+F"), () -> {
            if (explorer != null && active == null) {
                explorer.search();
            }
        });
        // ListView consumes Escape before scene accelerators run.
        var escape = new KeyCodeCombination(KeyCode.ESCAPE);
        scene.addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (!escape.match(event)) {
                return;
            }
            if (active != null) {
                cancel();
            } else if (explorer != null) {
                explorer.clear();
            } else {
                return;
            }
            event.consume();
        });
        home();
        stage.show();
        root.requestFocus();
        if (getParameters() != null) {
            smoke = getParameters().getRaw().contains("--smoke-test");
            if (smoke || getParameters().getRaw().contains("--demo")) {
                demo();
            }
        }
    }

    void home() {
        stopLoading();
        if (explorer != null) {
            explorer.dispose();
        }
        explorer = null;
        var art = new Canvas();
        var background = new Pane(art);
        background.setMinSize(0, 0);
        background.widthProperty()
                .addListener((o, a, b) -> Art.backdrop(art, b.doubleValue(), background.getHeight()));
        background.heightProperty()
                .addListener((o, a, b) -> Art.backdrop(art, background.getWidth(), b.doubleValue()));
        var header = row(9, brand(), spacer(), icon(SHIELD, 17, MINT), label("Offline & read-only", "muted"));
        header.setPadding(new Insets(25, 32, 0, 32));
        var headline = row(9, label("Everything leaves a trace.", "headline"), label("See yours.", "end"));
        headline.setAlignment(Pos.CENTER);
        var open = button("Choose folder", FOLDER, "primary", this::choose);
        var demo = button("Explore demo", COMPASS, "outline", this::demo);
        demo.setId("demo");
        var actions = row(12, open, demo);
        actions.setAlignment(Pos.CENTER);
        actions.getStyleClass().add("actions");
        var drop = row(7, icon(DRAG, 16, SOFT), label("Or drop a folder anywhere", "muted"));
        drop.setAlignment(Pos.CENTER);
        var island = Art.island();
        island.setMouseTransparent(true);
        var center = new VBox(13, island, headline,
                label("Explore disk usage by folder, file type and modification date.", "intro"), actions, drop);
        center.setAlignment(Pos.CENTER);
        VBox.setMargin(actions, new Insets(18, 0, 4, 0));
        var note = label("Footprint reads file metadata only. Scans stay in memory.", "muted");
        BorderPane.setAlignment(note, Pos.CENTER);
        BorderPane.setMargin(note, new Insets(0, 0, 30, 0));
        root.getChildren().setAll(background, new BorderPane(center, header, null, note, null));
    }

    void choose() {
        var chooser = new DirectoryChooser();
        chooser.setTitle("Choose a local folder to map");
        var choice = chooser.showDialog(stage);
        if (choice != null) {
            scan(choice.toPath());
        }
    }

    private void demo() {
        String fixture = smoke ? getParameters().getNamed().get("fixture") : null;
        run("Preparing demo", progress -> {
            if (smoke) {
                if (fixture == null) {
                    throw new IOException("Missing package fixture.");
                }
                verifyPackage(Path.of(fixture));
            }
            return Demo.scan();
        }, scan -> {
            show(scan, true, ExplorerState.initial(scan));
            if (smoke) {
                Platform.runLater(this::finishSmokeTest);
            }
        });
    }

    private void finishSmokeTest() {
        if (stage.isShowing() && root.lookup("#space") != null && root.snapshot(null, null).getWidth() > 0) {
            System.out.println("FOOTPRINT_SMOKE_OK");
            Platform.exit();
        } else {
            System.exit(1);
        }
    }

    private void verifyPackage(Path fixture) throws IOException {
        var scan = scanner.scan(fixture, progress -> {
        });
        var file = scan.get(Path.of("sample.dat"));
        if (scan.missed() != 0 || scan.total().files() != 1 || file == null || !file.visible()) {
            throw new IOException("Bundled runtime could not measure the package fixture.");
        }
    }

    void scan(Path folder) {
        scan(folder, "Reading folder metadata", ExplorerState::initial);
    }

    void scan(Path folder, String title, Function<Scan, ExplorerState> view) {
        run(title, progress -> scanner.scan(folder, progress),
                scan -> show(scan, false, view.apply(scan)));
    }

    private void show(Scan scan, boolean demo, ExplorerState view) {
        var next = new Explorer(this, scan, demo, view);
        if (explorer != null) {
            explorer.dispose();
        }
        explorer = next;
        root.getChildren().setAll(explorer);
        explorer.requestFocus();
    }

    private interface Load {
        Scan read(Consumer<MetadataScanner.Progress> progress) throws IOException;
    }

    private void run(String title, Load load, Consumer<Scan> ready) {
        stopLoading();
        if (explorer != null) {
            explorer.cancelQuery();
        }
        var status = label("", "muted");
        var progress = new ProgressBar();
        progress.setPrefWidth(300);
        var panel = new VBox(18, Art.mark(40), label(title, "section"), progress, status,
                button("Cancel", null, "outline", this::cancel));
        panel.setAlignment(Pos.CENTER);
        panel.getStyleClass().add("loading");
        var task = new Task<Scan>() {
            @Override
            protected Scan call() throws IOException {
                updateMessage("Starting…");
                return load.read(p -> updateMessage((p.indexing() ? "Building map" : "Scanning") + "   ·   "
                        + count(p.files()) + " checked"));
            }
        };
        status.textProperty().bind(task.messageProperty());
        var loading = new Loading(task, panel);
        active = loading;
        root.getChildren().forEach(child -> child.setDisable(true));
        root.getChildren().add(panel);
        panel.getChildren().getLast().requestFocus();
        task.setOnSucceeded(event -> {
            if (active != loading) {
                return;
            }
            active = null;
            ready.accept(task.getValue());
        });
        task.setOnFailed(event -> {
            if (active != loading) {
                return;
            }
            var error = task.getException();
            cancel();
            if (error instanceof CancellationException) {
                return;
            }
            if (smoke) {
                System.err.println("Package check failed (" + error.getClass().getSimpleName() + ").");
                System.exit(1);
                return;
            }
            String detail;
            if (error instanceof OutOfMemoryError || error instanceof ScanBudget.InsufficientMemory) {
                detail = "There isn’t enough memory to index this folder. Choose a smaller folder.";
            } else {
                detail = "Choose a readable folder inside a local drive. "
                        + "Drive roots, links, offline placeholders and network paths are unsupported.";
            }
            message("Couldn’t scan this folder", detail);
        });
        worker.execute(task);
    }

    private void cancel() {
        stopLoading();
        if (explorer != null) {
            explorer.restoreSearch();
        }
    }

    private void stopLoading() {
        var loading = active;
        if (loading == null) {
            return;
        }
        active = null;
        loading.task().cancel(true);
        root.getChildren().remove(loading.panel());
        root.getChildren().forEach(child -> child.setDisable(false));
    }

    void message(String title, String detail) {
        var alert = new Alert(Alert.AlertType.INFORMATION, detail, ButtonType.OK);
        alert.initOwner(stage);
        alert.setTitle("Footprint");
        alert.setHeaderText(title);
        alert.setGraphic(null);
        alert.setResizable(true);
        if (detail.contains("\n")) {
            var text = new TextArea(detail);
            text.setEditable(false);
            text.setWrapText(true);
            text.setPrefColumnCount(56);
            text.setPrefRowCount(16);
            alert.getDialogPane().setContent(text);
        }
        alert.showAndWait();
    }

    @Override
    public void stop() {
        stopLoading();
        if (explorer != null) {
            explorer.dispose();
        }
        worker.shutdownNow();
    }
}
