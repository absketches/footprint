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
    private final SearchSession search; // Typing delay and worker for searches and large folders
    private FileQuery.Matches matches; // Both sort orders for the active scan-wide search

    private final StorageMap map; // Folder tiles and zoom controls
    private final Button listSwitch; // Switches between the list and the current tab's visual layout
    private final Button filters; // Opens the filter dialog
    private final Map<Mode, Button> tabs = new EnumMap<>(Mode.class); // Navigation buttons by mode
    private final BorderPane center = new BorderPane(); // Folder view or scan-wide search results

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
    private static final int INLINE_GROUP_LIMIT = 1024; // Sort wider folders off the JavaFX thread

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

        listSwitch = tool(LIST, "Show as list", this::switchLayout);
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
            return TimeView.color(Filter.Age.of(entry.modified(), scan.time()));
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

    // A folder changes presentation. An active search keeps its worker and both result orders.
    private void switchTab(Mode mode) {
        if (state.mode() == mode) {
            return;
        }
        if (state.query().empty()) {
            render(current().tab(mode));
            return;
        }
        state = state.tab(mode);
        updateTabs();
        refreshFolderColors.run();
        if (center.getCenter() == files) {
            if (state.filter().category() != null) {
                showFiles(state.rows(matches));
            } else {
                files.refresh();
            }
        }
        showSelection();
    }

    private void switchLayout() {
        var next = current().asList(!state.list());
        if (!next.grouped()) {
            render(next);
            return;
        }
        // Keep the expanded heading and reuse completed or pending grouping work.
        var previous = state;
        state = next;
        updateNavigation(previous, false);
        if (center.getCenter() instanceof TimeView view) {
            showGroup(view);
        }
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

        // A file opened from Largest items may belong to a nested folder.
        int row = state.rowOf(entry, files.getItems());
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
        if (previous == null || state.mode() != previous.mode()) {
            updateTabs();
        }
        if (previous == null || previous.list() != state.list() || previous.mode() != state.mode()) {
            listSwitch.setGraphic(icon(state.list() ? GRID : LIST, 17, SOFT));
            String visual = state.mode() == Mode.TIME ? "Show tiles" : "Show map";
            listSwitch.setAccessibleText(state.list() ? visual : "Show list");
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
        matches = null;
        updateNavigation(previous, !request.empty());
        updateSidebar(previous);
        if (previous != null && previous.mode() != state.mode()) {
            refreshFolderColors.run();
        }
        center.setTop(null);
        center.setBottom(null);
        if (center.getCenter() instanceof TimeView view) {
            view.show(null);
        }
        center.setCenter(null);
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
        if (state.mode() == Mode.TIME && parent.visible()) {
            var order = label("Modified · Oldest first", "muted");
            order.setMinWidth(Region.USE_PREF_SIZE);
            path.getChildren().add(order);
        } else if (!state.list() && parent.visible()) {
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
        if (state.mode() == Mode.TIME) {
            showTime(entries);
            return;
        }
        showSpaceHint();
        if (state.list()) {
            showFiles(entries);
        } else {
            center.setCenter(map);
            BorderPane.setMargin(map, new Insets(0, 19, 0, 19));
            map.display(parent, entries, state.selected());
        }
    }

    private void showTime(List<Entry> entries) {
        if (entries.size() <= INLINE_GROUP_LIMIT) {
            showGroups(TimeGroup.groupByAge(entries, scan.time()));
            return;
        }
        var progress = label("Grouping by modification date…", "muted");
        center.setBottom(progress);
        search.submit(() -> TimeGroup.groupByAge(entries, scan.time()), groups -> {
            boolean resumeNavigation = getScene().getFocusOwner() == progress;
            center.setBottom(null);
            var view = showGroups(groups);
            if (resumeNavigation) {
                view.content().requestFocus();
            }
        }, () -> {
            center.setBottom(null);
            center.setCenter(empty("Couldn’t group these items", "Switch to Space or try a smaller folder."));
            restoreFocus();
        });
    }

    private TimeView showGroups(List<TimeGroup> groups) {
        var initial = state.selected() == null ? groups.getFirst().age()
                : Filter.Age.of(state.selected().modified(), scan.time());
        var view = new TimeView(groups, initial, changed -> {
            select(null);
            showGroup(changed);
        });
        BorderPane.setMargin(view, new Insets(0, 23, 16, 23));
        center.setCenter(view);
        showGroup(view);
        return view;
    }

    private void showGroup(TimeView view) {
        var group = view.expanded();
        if (group != null && state.list()) {
            view.show(files);
            replaceRows(group.items());
            scrollToSelection();
            return;
        }
        if (!files.getItems().isEmpty()) {
            replaceRows(List.of());
        }
        if (group == null) {
            view.show(null);
            return;
        }
        var tiles = new TimeTiles(group, scan, actions, this::select, this::enter, this::clear);
        tiles.selectionChanged(state);
        view.show(tiles);
    }

    private void showSpaceHint() {
        var legend = row(7);
        legend.setPadding(new Insets(14, 23, 16, 23));
        legend.getChildren().addAll(icon(INFO, 15, SOFT),
                label("Size on disk", "muted"), spacer(),
                label(state.list() ? "Enter to explore a folder" : "Double-click a folder to explore", "muted"));
        tooltip(legend, DISK_HELP);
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
        if (center.getCenter() instanceof TimeView view && view.content() instanceof TimeTiles tiles) {
            tiles.selectionChanged(state);
        }
        showSelection();
    }

    private void showSelection() {
        Entry item = state.selected();
        if (center.getCenter() == map) {
            map.select(item);
        }
        if (item == null) {
            details.getChildren().setAll(label("Details", "eyebrow"), label("No selection", "muted"));
        } else {
            Inspector.display(details, scan, state, name(item), this::color, actions, this::enter,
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
        if (center.getCenter() instanceof TimeView view && view.content() != null) {
            view.content().requestFocus();
        } else if (center.getCenter() == files) {
            files.requestFocus();
        } else if (state.grouped() && center.getBottom() != null) {
            center.getBottom().requestFocus();
        } else {
            tabs.get(state.mode()).requestFocus();
        }
    }

    private void setupList() {
        files.setId("files");
        files.setMinHeight(0);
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
        files.setCellFactory(view -> new FileRow(this::enter, this::color, item -> amount(scan, item), () -> state));
    }

    // Programmatic row changes must never be treated as user selection.
    private void replaceRows(List<Entry> rows) {
        // Short groups should leave the next heading immediately below their last row.
        files.setMaxHeight(state.grouped() ? rows.size() * files.getFixedCellSize() + 2 : Region.USE_COMPUTED_SIZE);
        files.setAccessibleText(state.oldestFirst() ? "Items ordered by modification date, oldest first"
                : "Files and folders ordered by size on disk, largest first");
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
        replaceRows(entries);
        BorderPane.setMargin(files, new Insets(0, 23, 12, 23));
        center.setCenter(entries.isEmpty() ? empty("No matches", "Try another name or filter.") : files);
        scrollToSelection();
    }

    private void scrollToSelection() {
        // Show the start of a reordered result, even if the selected file moved down.
        int index = state.query().empty() ? files.getSelectionModel().getSelectedIndex() : 0;
        if (index > 0) {
            // Group headings can change the viewport. Scrolling the last row to the
            // top of a short list would hide earlier rows even when they all fit.
            center.applyCss();
            center.layout();
            var insets = files.getInsets();
            double height = files.getHeight() - insets.getTop() - insets.getBottom();
            int visible = (int) (height / files.getFixedCellSize());
            index = Math.min(index, files.getItems().size() - visible);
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
        search.submit(() -> request.search(scan), result -> {
            matches = result;
            var entries = state.rows(result);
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
        // A pending search or wide folder has no rows yet. Resume it after a cancelled scan.
        if (next != state || center.getCenter() == null) {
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
