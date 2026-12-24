package footprint.desktop;

import footprint.core.Category;
import footprint.core.Entry;
import footprint.core.Scan;
import footprint.desktop.ExplorerState.Mode;
import javafx.beans.value.ChangeListener;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;

import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

import static footprint.core.Scan.ROOT;
import static footprint.desktop.FolderSummary.DISK_HELP;
import static footprint.desktop.Ui.Icon;
import static footprint.desktop.Ui.Icon.CLOCK;
import static footprint.desktop.Ui.Icon.CLOSE;
import static footprint.desktop.Ui.Icon.FILTER;
import static footprint.desktop.Ui.Icon.GRID;
import static footprint.desktop.Ui.Icon.INFO;
import static footprint.desktop.Ui.Icon.LIST;
import static footprint.desktop.Ui.Icon.MINUS;
import static footprint.desktop.Ui.Icon.PLUS;
import static footprint.desktop.Ui.Icon.RESET;
import static footprint.desktop.Ui.Icon.RIGHT;
import static footprint.desktop.Ui.Icon.SEARCH;
import static footprint.desktop.Ui.Icon.UP;
import static footprint.desktop.Ui.MINT;
import static footprint.desktop.Ui.PALETTE;
import static footprint.desktop.Ui.SOFT;
import static footprint.desktop.Ui.amount;
import static footprint.desktop.Ui.button;
import static footprint.desktop.Ui.grow;
import static footprint.desktop.Ui.icon;
import static footprint.desktop.Ui.label;
import static footprint.desktop.Ui.row;
import static footprint.desktop.Ui.singleLine;
import static footprint.desktop.Ui.spacer;
import static footprint.desktop.Ui.tool;
import static footprint.desktop.Ui.tooltip;

final class Explorer extends BorderPane {
    private final FootprintApp app; // Starts scans and handles top-level navigation
    private final Scan scan; // The index shared by both tabs
    private final ItemActions actions; // Copy and reveal for this scan
    private final Map<Path, String> colors; // Stable colors for top-level folders

    private final TextField query = new TextField(); // Draft search text
    private final SearchSession search; // Typing delay and search worker for this scan

    private final StorageMap map; // Folder tiles and zoom controls
    private final Button listSwitch; // Toggles map and list
    private final Button filters; // Opens the filter dialog
    private final Map<Mode, Button> tabs = new EnumMap<>(Mode.class); // Navigation buttons by mode
    private final BorderPane center = new BorderPane(); // Map, list or empty state

    private final ScrollPane sidebar; // Scroll to the search field on the Find shortcut
    private final VBox folders = new VBox(10); // Sidebar folder rows
    private Runnable refreshFolderColors; // Recolor rows without resetting scroll
    private final Consumer<Category> highlightType; // Update the active category in place
    private final VBox details = new VBox(15); // Inspector for the current selection
    private final Label scale = label("100%", "muted"); // Current zoom percentage
    private final ListView<Entry> files = new ListView<>(); // Shared by folder lists and search results

    private final String rootName; // Display name of the selected root
    private ExplorerState state; // Navigation, query and selection
    private final ChangeListener<Entry> rowSelection = (o, old, item) -> select(item); // User changes only

    private static Icon tabIcon(Mode mode) {
        return switch (mode) {
            case SPACE -> GRID;
            case TIME -> CLOCK;
        };
    }

    Explorer(FootprintApp app, Scan scan, boolean demo, ExplorerState initial) {
        this.app = app;
        this.scan = scan;
        actions = new ItemActions(app, scan);

        query.setText(initial.query().text());
        search = new SearchSession(query, () -> applyQuery(state.filter()));
        rootName = singleLine(scan.root().getFileName());
        colors = folderColors(scan.children(ROOT));

        map = new StorageMap(scan, this::color, this::select, this::enter,
                () -> render(current().asList(true)), percent -> scale.setText(percent + "%"));
        scale.setMinWidth(Region.USE_PREF_SIZE);
        map.otherItems().setMinWidth(Region.USE_PREF_SIZE);
        // A resize can hide the shortcut without a navigation or selection change.
        map.otherItems().visibleProperty().addListener((o, wasVisible, visible) -> {
            if (!visible) {
                restoreFocus();
            }
        });
        map.setOnContextMenuRequested(event -> {
            Entry item = event.isKeyboardTrigger() ? state.selected() : map.itemAt(event.getX(), event.getY());
            if (item == null) {
                return;
            }
            select(item);
            actions.show(map, event, item);
        });
        addEventHandler(KeyEvent.KEY_PRESSED, event -> actions.shortcut(event, state.selected()));

        listSwitch = tool(LIST, "Show as list", () -> render(current().asList(!state.list())));
        listSwitch.setId("list");
        filters = tool(FILTER, "Filter by size, type or modification age", this::editFilter);
        filters.setId("filters");

        var info = new ScanInfo(app, scan, demo, this::rescan, actions);
        setTop(info.header());
        setBottom(info.status());
        setCenter(workspace());
        var types = new VBox(10);
        highlightType = Sidebar.types(types, scan,
                category -> applyQuery(state.filter().withCategory(category)));
        sidebar = buildSidebar(types);
        setLeft(sidebar);
        setRight(sideScroll(details, 265, "details"));
        setupList();
        render(initial);
    }

    private static Map<Path, String> folderColors(List<Entry> roots) {
        var colors = new HashMap<Path, String>();
        for (int i = 0; i < Math.min(roots.size(), PALETTE.size()); i++) {
            colors.put(roots.get(i).path(), PALETTE.get(i));
        }
        return Map.copyOf(colors);
    }

    private String color(Entry entry) {
        if (state.mode() == Mode.TIME) {
            return ageColor(Filter.Age.of(entry.modified(), scan.time()));
        }
        var path = entry.path();
        if (path.equals(ROOT)) {
            return MINT;
        }
        if (entry.folder() || path.getNameCount() == 1) {
            var color = colors.get(path.getName(0));
            return color != null ? color : PALETTE.get(Math.floorMod(path.hashCode(), PALETTE.size()));
        }
        return PALETTE.get(entry.category().ordinal());
    }

    private static String ageColor(Filter.Age age) {
        return switch (age) {
            case MONTH -> MINT;
            case YEAR -> "#89b9ef";
            case FIVE_YEARS -> "#efb974";
            case OLDER -> "#df9992";
            case UNKNOWN -> "#98a6ac";
        };
    }

    private String name(Entry entry) {
        return entry.path().equals(ROOT) ? rootName : singleLine(entry.component());
    }

    // Include edits still waiting for the typing delay when another action intervenes.
    private ExplorerState current() {
        return current(state.filter());
    }

    private ExplorerState current(Filter filter) {
        return state.search(new FileQuery(query.getText(), filter));
    }

    private void applyQuery(Filter filter) {
        search.stopTyping();
        var next = current(filter);
        if (next != state || search.failed()) {
            render(next);
        }
    }

    private void rescan() {
        var previous = state;
        var text = query.getText();
        app.scan(scan.root(), "Refreshing folder", scan -> previous.refreshed(scan, text));
    }

    private ScrollPane sideScroll(VBox content, int width, String style) {
        var pane = new ScrollPane(content);
        pane.setFitToWidth(true);
        pane.setFitToHeight(true);
        pane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        pane.setMinWidth(width);
        pane.setPrefWidth(width);
        pane.setMaxWidth(width);
        pane.getStyleClass().add(style);
        return pane;
    }

    private ScrollPane buildSidebar(VBox types) {
        query.setPromptText("Search this scan…");
        query.setAccessibleText("Search names and paths in the whole scan");
        query.getStyleClass().add("search");
        var searchBox = row(6, icon(SEARCH, 16, SOFT), grow(query));
        searchBox.getStyleClass().add("search-box");

        var content = new VBox(20, row(5, grow(searchBox), filters), new VBox(10, folders, types));
        content.getStyleClass().add("rail");
        return sideScroll(content, 237, "sidebar");
    }

    private void updateSidebar(ExplorerState previous) {
        if (previous == null || !state.scope().equals(previous.scope())) {
            folders.getChildren().clear();
            refreshFolderColors = new Sidebar(scan, state.scope(), this::color, this::navigate, actions)
                    .folders(folders);
        }
        if (previous == null || state.filter().category() != previous.filter().category()) {
            highlightType.accept(state.filter().category());
        }
    }

    private VBox workspace() {
        var nav = row(7);
        nav.getStyleClass().add("nav");
        for (Mode m : Mode.values()) {
            String id = m.name().toLowerCase(Locale.ROOT);
            var tab = button(Character.toUpperCase(id.charAt(0)) + id.substring(1), tabIcon(m), "tab",
                    () -> switchTab(m));
            tab.setId(id);
            tabs.put(m, tab);
            nav.getChildren().add(tab);
        }
        nav.getChildren().addAll(spacer(), listSwitch);
        return new VBox(nav, grow(center));
    }

    // Keep the search and selection. Only a file-type filter changes the order of the rows.
    private void switchTab(Mode mode) {
        if (state.mode() == mode) {
            return;
        }
        state = state.tab(mode);
        updateTabs();
        refreshFolderColors.run();
        if (center.getCenter() == map) {
            map.display(scan.get(state.scope()), scan.children(state.scope()), mode == Mode.TIME, state.selected());
        } else if (center.getCenter() == files) {
            if (state.filter().category() != null) {
                showFiles(state.rows(search.matches()));
            } else {
                files.refresh();
            }
        }
        if (center.getBottom() != null) {
            showLegend();
        }
        showSelection();
    }

    private void navigate(Path path) {
        openFolder(state.folder(path));
    }

    private void openFolder(ExplorerState next) {
        // Only navigation clears the draft. A resumed search can have an equivalent
        // applied term with different casing or whitespace.
        query.clear();
        render(next);
    }

    private void enter(Entry entry) {
        if (entry.folder()) {
            navigate(entry.path());
            return;
        }
        if (entry == state.selected()) {
            return;
        }

        // A file opened from Largest items needs a visible row, even on the map.
        int row = center.getCenter() == files ? state.rowOf(entry, files.getItems()) : -1;
        if (row < 0) {
            openFolder(state.containing(entry));
        } else {
            files.getSelectionModel().select(row);
            files.scrollTo(row);
        }
    }

    private void updateTabs() {
        tabs.forEach((mode, button) -> {
            boolean on = mode == state.mode();
            button.getStyleClass().remove("on");
            if (on) {
                button.getStyleClass().add("on");
            }
            button.setGraphic(icon(tabIcon(mode), 17, on ? MINT : SOFT));
        });
    }

    private void updateNavigation(ExplorerState previous, boolean searching) {
        if (previous == null) {
            updateTabs();
        }
        if (previous == null || previous.list() != state.list()) {
            listSwitch.setGraphic(icon(state.list() ? GRID : LIST, 17, SOFT));
            listSwitch.setAccessibleText(state.list() ? "Show map" : "Show list");
            tooltip(listSwitch, listSwitch.getAccessibleText());
        }
        listSwitch.setVisible(!searching && scan.get(state.scope()).visible());
        listSwitch.setManaged(listSwitch.isVisible());
        if (previous == null || !state.filter().equals(previous.filter())) {
            filters.getStyleClass().remove("current");
            if (!state.filter().equals(Filter.ALL)) {
                filters.getStyleClass().add("current");
            }
        }
    }

    private void render(ExplorerState next) {
        var previous = state;
        state = next;
        var request = state.query();
        search.reset();
        updateNavigation(previous, !request.empty());
        updateSidebar(previous);
        center.setTop(null);
        center.setBottom(null);
        if (!files.getItems().isEmpty()) {
            replaceRows(List.of());
        }
        if (request.empty()) {
            showFolder();
        } else {
            results(request);
        }
        showSelection();
    }

    private void showFolder() {
        var entries = scan.children(state.scope());
        var parent = scan.get(state.scope());
        var path = row(6);
        if (!state.scope().equals(ROOT)) {
            path.getChildren().add(tool(UP, "Parent folder", () -> navigate(parent.parent())));
            var rootCrumb = button(rootName, null, "crumb", () -> navigate(ROOT));
            actions.attach(rootCrumb, scan.total());
            path.getChildren().add(rootCrumb);
            if (state.scope().getNameCount() > 1) {
                path.getChildren().add(label(" /  …", "muted"));
            }
            path.getChildren().add(icon(RIGHT, 12, SOFT));
        }
        var folderTitle = label(name(parent), "section");
        actions.attach(folderTitle, parent);
        path.getChildren().addAll(folderTitle, spacer());
        if (!state.list() && parent.visible()) {
            path.getChildren().addAll(map.otherItems(), tool(MINUS, "Zoom out", () -> map.zoom(.8)), scale,
                    tool(PLUS, "Zoom in", () -> map.zoom(1.25)), tool(RESET, "Reset view", () -> map.zoom(0)));
        }
        center.setTop(FolderSummary.display(path, scan, parent));
        if (entries.isEmpty()) {
            if (parent.unmeasured() > 0) {
                center.setCenter(empty("Size on disk unavailable",
                        "The filesystem could not report storage for these files."));
            } else if (scan.hasObservedChildren(state.scope())) {
                center.setCenter(empty("No items to show", "Only items with measured disk usage appear here."));
            } else {
                center.setCenter(empty(scan.partial(state.scope()) ? "No items observed here"
                        : scan.hasExclusions(state.scope()) ? "No regular files or folders here"
                                : "This folder is empty",
                        "Choose another folder to keep exploring."));
            }
            return;
        }
        showLegend();
        if (state.list()) {
            showFiles(entries);
        } else {
            center.setCenter(map);
            BorderPane.setMargin(map, new Insets(0, 19, 0, 19));
            map.display(parent, entries, state.mode() == Mode.TIME, state.selected());
        }
    }

    private void showLegend() {
        var legend = row(7);
        legend.setPadding(new Insets(14, 23, 16, 23));
        if (state.mode() == Mode.TIME) {
            legend.getChildren().add(label("Modified", "muted"));
            for (var age : Filter.Age.values()) {
                legend.getChildren().addAll(new Circle(4, Color.web(ageColor(age))),
                        label(age.toString(), "small"));
            }
            tooltip(legend, "Colors show time since the last modification. Each folder has its own date. "
                    + "Files inside it can have more recent dates.");
        } else {
            legend.getChildren().addAll(icon(INFO, 15, SOFT),
                    label("Size on disk", "muted"), spacer(),
                    label(state.list() ? "Enter to explore a folder" : "Double-click a folder to explore",
                            "muted"));
            tooltip(legend, DISK_HELP);
        }
        center.setBottom(legend);
    }

    private void select(Entry item) {
        if (state.selected() == item) {
            return;
        }
        state = state.select(item);
        if (item == null) {
            files.getSelectionModel().clearSelection();
        }
        showSelection();
    }

    private void showSelection() {
        Entry item = state.selected();
        map.select(item);
        if (item == null) {
            details.getChildren().setAll(label("Details", "eyebrow"), label("No selection", "muted"));
        } else {
            Inspector.display(details, scan, item, name(item), this::color, actions, this::enter,
                    file -> openFolder(state.containing(file)), () -> select(null));
        }
        restoreFocus();
    }

    // Keep focus on surviving controls. If the action removed its own button,
    // give the next keystroke to the workspace before JavaFX defaults to Home.
    private void restoreFocus() {
        var scene = getScene();
        if (scene == null || isDisabled()) {
            return;
        }
        var owner = scene.getFocusOwner();
        if (owner != null && owner.getScene() == scene && owner.isVisible() && !owner.isDisabled()) {
            return;
        }
        if (center.getCenter() == files) {
            files.requestFocus();
        } else {
            tabs.get(state.mode()).requestFocus();
        }
    }

    private void setupList() {
        files.setId("files");
        actions.attach(files);
        files.setFixedCellSize(55);
        files.setOnKeyPressed(e -> {
            var selected = files.getSelectionModel().getSelectedItem();
            if (selected != null && e.getCode() == KeyCode.ENTER) {
                enter(selected);
            }
            if (e.getCode() == KeyCode.BACK_SPACE) {
                clear();
            }
        });
        files.setCellFactory(view -> new FileRow(this::enter, this::color, item -> amount(scan, item)));
    }

    // Programmatic row changes must never be treated as user selection.
    private void replaceRows(List<Entry> rows) {
        var selection = files.getSelectionModel();
        selection.selectedItemProperty().removeListener(rowSelection);
        try {
            // JavaFX searches for the old selection and compares consecutive lists by value.
            // Detach the old rows first so switching tabs never walks their common prefix.
            selection.clearSelection();
            files.setItems(FXCollections.emptyObservableList());
            if (rows.isEmpty()) {
                return;
            }
            files.setItems(FXCollections.observableList(rows));
            int index = state.selectedRow(rows);
            if (index >= 0) {
                selection.select(index);
            } else {
                // JavaFX focuses row zero on replacement, so Down would skip it.
                files.getFocusModel().focus(-1);
            }
        } finally {
            selection.selectedItemProperty().addListener(rowSelection);
        }
    }

    private void showFiles(List<Entry> entries) {
        files.setAccessibleText(state.oldestFirst() ? "Files ordered by modification date, oldest first"
                : "Files and folders ordered by size on disk, largest first");
        replaceRows(entries);
        BorderPane.setMargin(files, new Insets(0, 23, 12, 23));
        center.setCenter(entries.isEmpty() ? empty("No matches", "Try another name or filter.") : files);
        // Show the start of a reordered result, even if the selected file moved down.
        int index = state.query().empty() ? files.getSelectionModel().getSelectedIndex() : 0;
        if (index > 0) {
            // The folder heading and legend change the viewport height after a search.
            center.applyCss();
            center.layout();
        }
        files.scrollTo(Math.max(0, index));
    }

    void search() {
        sidebar.setVvalue(sidebar.getVmin());
        query.requestFocus();
        query.selectAll();
    }

    void clear() {
        if (!query.getText().isEmpty() || !state.query().empty()) {
            navigate(state.scope());
        } else if (!state.scope().equals(ROOT)) {
            navigate(scan.get(state.scope()).parent());
        }
    }

    private void editFilter() {
        FilterDialog.choose(getScene().getWindow(), state.filter()).ifPresent(this::applyQuery);
    }

    private void results(FileQuery request) {
        var heading = label("Searching…", "section");
        var top = new VBox(8, row(6, heading, spacer(), button("Clear", CLOSE, "outline", this::clear)),
                label("Across " + rootName + "   ·   " + request.filter().describe(), "muted"));
        top.setPadding(new Insets(22));
        center.setTop(top);
        center.setCenter(null);
        search.find(scan, request, () -> {
            var entries = state.rows(search.matches());
            heading.setText(entries.size() + (entries.size() == 1 ? " match" : " matches"));
            state = state.results(entries);
            showFiles(entries);
            showSelection();
        }, () -> {
            heading.setText("Search failed");
            var failure = empty("Couldn’t finish the search", "Press Enter to retry or try a narrower filter.");
            failure.getChildren().add(button("Retry", SEARCH, "outline", () -> applyQuery(state.filter())));
            center.setCenter(failure);
        });
    }

    void dispose() {
        search.reset();
        actions.dispose();
    }

    void restoreSearch() {
        var next = current();
        if (next != state || search.interrupted(state.query())) {
            render(next);
        } else {
            restoreFocus();
        }
    }

    void cancelQuery() {
        search.pause();
    }

    private static VBox empty(String title, String detail) {
        var description = label(detail, "muted");
        description.setWrapText(true);
        var pane = new VBox(15, Art.mark(40), label(title, "section"), description);
        pane.setAlignment(Pos.CENTER);
        pane.setPadding(new Insets(25));
        return pane;
    }
}
