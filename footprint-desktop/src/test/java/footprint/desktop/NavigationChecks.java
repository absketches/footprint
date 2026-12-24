package footprint.desktop;

import footprint.core.Entry;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.PickResult;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.stage.Window;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Navigation, scan-wide search and selection across tabs and refreshes. */
final class NavigationChecks {
    private NavigationChecks() {
    }

    static void demoNavigation(Preview ui) {
        ui.step(() -> ui.capture("welcome"));
        ui.step(() -> ui.click("demo"));
        ui.until(() -> ui.lookup("#space") != null);
        ui.step(() -> ui.capture("space"));
        ui.step(() -> moveOnMap(ui, 12, 12));
        ui.until(() -> visibleTip().startsWith("Pictures "));
        ui.step(() -> {
            var map = (StorageMap) ui.lookup("#storage-map");
            moveOnMap(ui, map.getWidth() - 12, map.getHeight() - 12);
        });
        ui.until(() -> visibleTip().startsWith("Desktop "));
        ui.step(() -> {
            moveOnMap(ui, 1, 1);
            if (!visibleTip().isEmpty()) {
                throw new AssertionError("A map gutter kept the previous tooltip");
            }
        });
        ui.step(() -> ui.click("time"));
        ui.step(() -> {
            var family = ui.scene().getRoot().lookupAll(".child").stream()
                    .filter(n -> n.getAccessibleText().startsWith("Family ")).findFirst().orElseThrow();
            var icon = (SVGPath) family.lookup("SVGPath");
            if (!Color.web("#89b9ef").equals(icon.getStroke())) {
                throw new AssertionError("Family should be colored by its own date");
            }
            if (ui.present("storage-map") || ui.present("age-unknown") || ui.present("age-older")
                    || !ui.lookup("#list").isVisible() || !ui.present("time-tiles")) {
                throw new AssertionError("Time should open the selected folder's nonempty age group");
            }
            var grid = (ScrollPane) ui.lookup("#time-tiles");
            grid.requestLayout();
            grid.layout();
            if (grid.isNeedsLayout()) {
                throw new AssertionError("An unchanged Time grid scheduled another layout");
            }
            var tiles = grid.lookupAll(".time-tile");
            var selected = ui.lookup(".time-tile:selected");
            if (tiles.size() != 4 || !selected.getAccessibleText().startsWith("Pictures ")
                    || tiles.stream().anyMatch(tile -> !tile.getLayoutBounds().equals(selected.getLayoutBounds()))) {
                throw new AssertionError("Time should give every item an equal tile and keep Pictures selected");
            }
            ui.capture("time");
            ui.click("list");
        });
        ui.step(() -> {
            checkInView(ui.files(), ui.fileCell(0));
            checkInView(ui.files(), ui.fileCell(3));
            ui.capture("time-list");
            ui.copyShortcut(ui.files(), true);
            ui.expectCopy("Pictures");
        });
        ui.step(() -> {
            var month = ui.lookup("#age-month");
            month.requestFocus();
            month.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.UP, false, false, false, false));
            ui.checkNoSelection();
            if (ui.files().getItems().size() != 2 || !ui.firstFileName().equals("Documents")) {
                throw new AssertionError("The year group should start with the oldest folder");
            }
            ui.selectFirstWithDown(ui.files());
            ui.copyShortcut(ui.files(), true);
            ui.expectCopy("Documents");
            ui.click("list");
        });
        ui.step(() -> {
            var grid = ui.lookup("#time-tiles");
            ui.copyShortcut(grid, true);
            ui.expectCopy("Documents");
            grid.requestFocus();
            grid.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.RIGHT, false, false, false, false));
            ui.copyShortcut(grid, true);
            ui.expectCopy("Desktop");
            pressSpace(ui.lookup("#age-year"));
            if (ui.present("files") || ui.present("time-tiles") || ui.present("copy-name")) {
                throw new AssertionError("A collapsed group left its selection active");
            }
        });
        ui.step(() -> {
            pressSpace(ui.typeButton("Video"));
            ui.click("space"); // Switch before the worker can display the matches.
        });
        ui.until(() -> ui.hasLabel("48 matches"));
        ui.step(() -> {
            if (ui.scene().getFocusOwner() != ui.typeButton("Video")) {
                throw new AssertionError("Activating a file type moved keyboard focus");
            }
            if (!ui.firstFileName().equals("Road trips 8.mov")) {
                throw new AssertionError("Space did not start with the largest video");
            }
            ui.capture("file-types");
            ui.click("time");
        });
        ui.step(() -> {
            if (!ui.firstFileName().equals("Short films 12.mp4")) {
                throw new AssertionError("Time did not start with the oldest video");
            }
            checkInView(ui.files(), ui.fileCell(0));
            ui.files().getSelectionModel().selectFirst();
        });
        ui.step(() -> {
            ui.capture("oldest-videos");
            ui.click("space");
        });
        ui.step(() -> {
            if (!ui.firstFileName().equals("Road trips 8.mov")
                    || !ui.typeButton("Video").getStyleClass().contains("current")) {
                throw new AssertionError("Returning to Space lost the video order or filter");
            }
            checkInView(ui.files(), ui.fileCell(0));
            ui.click("copy-name");
            ui.expectCopy("Short films 12.mp4");
            if (ui.present("reveal") || ui.present("copy-path") || ui.present("rescan")) {
                throw new AssertionError("Offered a local action in the demo");
            }
            ui.checkLabel("48 matches");
            ui.files().requestFocus();
            ui.escape();
            if (!ui.present("storage-map")) {
                throw new AssertionError("Escape did not clear the focused results");
            }
        });
        ui.step(ui::compactWindow);
        ui.step(() -> {
            ui.capture("compact");
            var pictures = ui.scene().getRoot().lookupAll(".folder").stream()
                    .filter(n -> n.getAccessibleText().startsWith("Pictures ")).findFirst().orElseThrow();
            pressSpace(pictures);
        });
        ui.step(() -> {
            ui.checkLabel("Iceland");
            pressSpace(ui.scene().getFocusOwner());
            ui.checkLabel("Iceland"); // A second Space must not activate Home.
            ui.escape();
            ui.click("list");
        });
        ui.step(() -> ui.selectFirstWithDown(ui.files()));
        ui.step(() -> pressSpace(ui.lookup("#explore")));
        ui.step(() -> {
            ui.checkLabel("Iceland");
            if (ui.scene().getFocusOwner() != ui.files()) {
                throw new AssertionError("Exploring a folder did not focus its list");
            }
            var sidebar = (ScrollPane) ui.lookup(".sidebar");
            sidebar.setVvalue(sidebar.getVmax());
        });
        ui.step(() -> ui.shortcut(ui.scene().getRoot(), KeyCode.F, false));
        ui.step(() -> {
            if (ui.scene().getFocusOwner() != ui.search()) {
                throw new AssertionError("Find did not focus the search field");
            }
            checkInView(ui.lookup(".sidebar"), ui.search());
            ui.search().setText("Road trips 2.mov");
        });
        ui.until(() -> ui.hasLabel("1 match"));
        ui.step(() -> ui.typeButton("Images").fire());
        ui.until(() -> ui.hasLabel("0 matches"));
        ui.step(() -> {
            if (!ui.typeButton("Images").getStyleClass().contains("current")) {
                throw new AssertionError("The sidebar lost the active type");
            }
            ui.typeButton("Video").fire();
        });
        ui.until(() -> ui.hasLabel("1 match"));
        ui.step(() -> {
            ui.checkFileList("Road trips 2.mov");
            ui.escape();
            ui.submitSearch("Iceland");
        });
        ui.until(() -> ui.present("files") && ui.firstFileName().equals("Iceland"));
        ui.step(() -> {
            ((Button) ui.lookup(".child")).fire();
            if (!ui.search().getText().equals("Iceland") || ui.files().getSelectionModel().getSelectedIndex() != 1) {
                throw new AssertionError("A matching child should stay selected in the search results");
            }
        });
        ui.filterAtLeastOneGB();
        ui.until(() -> ui.hasLabel("1 match"));
        ui.step(() -> {
            ui.checkFileList("Iceland");
            ((Button) ui.lookup(".child")).fire();
            if (!ui.search().getText().isEmpty() || ui.lookup("#filters").getStyleClass().contains("current")
                    || ui.files().getSelectionModel().getSelectedIndex() != 0) {
                throw new AssertionError("A filtered-out child should open selected in its containing folder");
            }
            ui.checkLabel("Iceland");
            ui.click("copy-name");
            ui.expectCopy(ui.firstFileName());
        });
    }

    private static void pressSpace(Node control) {
        control.requestFocus();
        control.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", " ", KeyCode.SPACE, false, false, false, false));
        control.fireEvent(new KeyEvent(KeyEvent.KEY_RELEASED, "", " ", KeyCode.SPACE, false, false, false, false));
    }

    private static void moveOnMap(Preview ui, double x, double y) {
        var map = ui.lookup("#storage-map");
        var point = map.localToScene(x, y);
        var screen = map.localToScreen(x, y);
        map.fireEvent(new MouseEvent(MouseEvent.MOUSE_MOVED, point.getX(), point.getY(),
                screen.getX(), screen.getY(), MouseButton.NONE, 0,
                false, false, false, false, false, false, false, false, false, false,
                new PickResult(map, point.getX(), point.getY())));
    }

    private static String visibleTip() {
        return Window.getWindows().stream().filter(Tooltip.class::isInstance)
                .map(window -> ((Tooltip) window).getText()).findFirst().orElse("");
    }

    private static void checkInView(Node viewport, Node item) {
        var bounds = item.getLayoutBounds();
        var center = viewport.sceneToLocal(item.localToScene(bounds.getCenterX(), bounds.getCenterY()));
        if (!item.isVisible() || !viewport.getLayoutBounds().contains(center)) {
            throw new AssertionError("Offscreen control: " + item.getAccessibleText());
        }
    }

    static void browseIndex(Preview ui, Path wide, boolean checkLinks) {
        ui.scan(wide);
        ui.until(() -> ui.lookup("#folder-list") != null);
        if (checkLinks) {
            ui.checkReport("exclusions", "1   Symbolic link", "ignored-link", "Access denied");
        }
        ui.step(() -> {
            var sidebar = (ListView<?>) ui.lookup("#folder-list");
            if (sidebar.getItems().size() != 10) {
                throw new AssertionError("Missing folder in allocated view");
            }
            pressSpace(ui.lookup("#clear-selection"));
        });
        ui.step(() -> {
            if (ui.scene().getFocusOwner() != ui.lookup("#space")) {
                throw new AssertionError("Clearing selection did not focus the active map tab");
            }
            ui.click("list");
            ui.click("list");
            ui.checkLabel("No selection");
            if (ui.present("copy-path")) {
                throw new AssertionError("View change reselected the root");
            }
            // This file sorts beyond the map's individual tiles.
            ui.submitSearch("999.txt");
        });
        ui.until(() -> ui.hasLabel("1 match"));
        ui.step(() -> ui.click("explore"));
        ui.step(() -> {
            var list = ui.files();
            if (list == null || list.getItems().size() != 1034
                    || !(list.getSelectionModel().getSelectedItem() instanceof Entry file)
                    || !file.name().equals("999.txt")) {
                throw new AssertionError("Containing folder did not select the file in its sibling list");
            }
            checkInView(list, ui.fileCell(list.getSelectionModel().getSelectedIndex()));

            // Moving focus to the sidebar must not change the file selected in Details.
            var sidebar = (ListView<?>) ui.lookup("#folder-list");
            sidebar.requestFocus();
            ui.copyShortcut(ui.scene().getFocusOwner(), false);
            ui.expectCopy(null);
            ui.selectFirstWithDown(sidebar);
            var folder = (Entry) sidebar.getItems().getFirst();
            ui.copyShortcut(ui.scene().getFocusOwner(), false);
            ui.expectCopy(wide.resolve(folder.path()).toString());
            ui.copyShortcut(ui.scene().getFocusOwner(), true);
            ui.expectCopy(folder.name());
            list.requestFocus();
            ui.copyShortcut(ui.scene().getFocusOwner(), false);
            ui.expectCopy(wide.resolve("999.txt").toString());
            ui.click("clear-selection");
            ui.click("list");
        });
        ui.step(() -> {
            ui.checkLabel("1,034 files");
            var sidebar = (ListView<?>) ui.lookup("#folder-list");
            if (sidebar.getItems().size() != 10
                    || !((Entry) sidebar.getItems().getLast()).name().equals("Group-9")) {
                throw new AssertionError("Missing folder after the larger files");
            }
            sidebar.scrollTo(9);
        });
        ui.step(() -> {
            var sidebar = ui.lookup("#folder-list");
            ui.click("time");
            if (sidebar != ui.lookup("#folder-list")) {
                throw new AssertionError("Switching tabs replaced the folder list");
            }
            ui.checkLabel("No selection");
            // Cancel before background grouping can publish its result on the FX thread.
            ui.click("rescan");
            ui.escape();
        });
        ui.until(() -> ui.present("time-tiles"));
        ui.step(() -> {
            var grid = ui.lookup("#time-tiles");
            grid.requestFocus();
            grid.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.END, false, false, false, false));
        });
        ui.step(() -> {
            var grid = (ScrollPane) ui.lookup("#time-tiles");
            checkInView(grid, ui.lookup(".time-tile:selected"));
            if (grid.lookupAll(".time-tile").size() >= 1034) {
                throw new AssertionError("Offscreen entries should not each have a tile");
            }
            grid.setVvalue(0);
        });
        ui.step(() -> {
            var grid = ui.lookup("#time-tiles");
            if (grid.lookup(".time-tile:selected") != null) {
                throw new AssertionError("Scrolling away left a recycled tile selected");
            }
            grid.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.END, false, false, false, false));
        });
        ui.step(() -> {
            checkInView(ui.lookup("#time-tiles"), ui.lookup(".time-tile:selected"));
            ui.click("list");
        });
        ui.step(() -> {
            if (ui.files().getSelectionModel().getSelectedIndex() != 1033) {
                throw new AssertionError("Switching to the list lost the last tile");
            }
            ui.capture("wide");
            var sidebar = (ListView<?>) ui.lookup("#folder-list");
            var jump = sidebar.lookupAll(".folder").stream()
                    .filter(n -> n.getAccessibleText().startsWith("Group-9 "))
                    .findFirst().orElseThrow(() -> new AssertionError("Last folder unreachable"));
            checkInView(sidebar, jump);
            if (jump.lookupAll("SVGPath").stream().map(SVGPath.class::cast)
                    .noneMatch(icon -> Color.web(Ui.MINT).equals(icon.getStroke()))) {
                throw new AssertionError("Folder icon did not switch to its modification age");
            }
            ui.menu(jump, "Copy full path");
            ui.expectCopy(wide.resolve("Group-9").toString());
            var child = wide.resolve("Group-9/child.txt");
            try {
                Files.move(child, child.resolveSibling("moved.txt"));
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
            ((Button) jump).fire();
        });
        ui.step(() -> {
            ui.checkLabel("1 file");
            if (!ui.present("age-month")) {
                throw new AssertionError("Opening a subfolder lost its Time view");
            }
        });
        ui.step(() -> {
            ui.checkFileList("child.txt");
            ui.search().setText("Group-8" + File.separator);
        });
        ui.until(() -> ui.hasLabel("1 match"));
        ui.step(() -> {
            ui.click("copy-path");
            ui.expectCopy(wide.resolve("Group-8/child.txt").toString());
            // Cancel before the cleared search has passed its typing delay.
            ui.search().clear();
            ui.click("rescan");
            ui.escape();
            ui.checkFileList("child.txt");
            ui.checkNoSelection();
            ui.files().requestFocus();
            ui.escape();
        });
        ui.step(() -> {
            ui.checkLabel("1,034 files");
            ui.checkLabel("Folders  ·  10");
            ui.typeButton("Documents").fire();
        });
        ui.until(() -> ui.hasLabel("1034 matches"));
        ui.step(() -> {
            var search = ui.search();
            ui.submitSearch("child.txt");
            // Stay in one FX callback so the worker cannot publish its results before Cancel.
            search.setText(" CHILD.txt ");
            ui.click("rescan");
            var heading = ui.lookup(".section");
            ui.app.scan(wide);
            if (heading == null || heading != ui.lookup(".section")) {
                throw new AssertionError("Replacing a scan restarted the old search");
            }
            ui.escape();
            if (!search.getText().equals(" CHILD.txt ")) {
                throw new AssertionError("Resuming a pending search rewrote the draft");
            }
        });
        ui.until(() -> ui.hasLabel("10 matches"));
        ui.step(() -> {
            var list = ui.files();
            list.getSelectionModel().selectLast();
            var selected = (Entry) list.getSelectionModel().getSelectedItem();
            ui.click("space");
            if (list.getSelectionModel().getSelectedItem() != selected) {
                throw new AssertionError("Reordering selected another file");
            }
            ui.checkLabel("10 matches");
            if (!ui.typeButton("Documents").getStyleClass().contains("current")
                    || !ui.search().getText().equals(" CHILD.txt ")) {
                throw new AssertionError("Switching tabs lost the query or the filter");
            }
            var rows = list.getItems();
            ui.typeButton("Documents").fire();
            var search = ui.search();
            search.setText("child.tx");
            ui.submitSearch(" CHILD.txt ");
            search.setText("Child.txt");
            ui.click("rescan");
            ui.escape();
            if (list.getItems() != rows) {
                throw new AssertionError("An unchanged query replaced the results");
            }
            ui.copyShortcut(ui.lookup(".folder.current"), false);
            ui.expectCopy(wide.resolve(selected.path()).toString());
            ui.search().setText("Group-9" + File.separator);
            // Cancel during the search debounce. The pending query must resume on the old scan.
            ui.click("rescan");
            ui.escape();
        });
        ui.until(() -> ui.hasLabel("1 match"));
        var typed = " group-9" + File.separator + " ";
        ui.step(() -> {
            ui.checkFileList("child.txt");
            ui.search().setText(typed);
            ui.click("rescan");
        });
        ui.until(() -> ui.hasLabel("1 match") && ui.hasLabel("moved.txt"));
        ui.step(() -> {
            ui.checkFileList("moved.txt");
            ui.checkNoSelection();
            if (!ui.typeButton("Documents").getStyleClass().contains("current")
                    || !ui.search().getText().equals(typed)) {
                throw new AssertionError("Refresh lost the search or type filter");
            }
            ui.selectFirstWithDown(ui.files());
            ui.click("copy-path");
            ui.expectCopy(wide.resolve("Group-9/moved.txt").toString());
            ui.click("explore");
        });
        ui.step(() -> {
            ui.checkLabel("1 file");
            ui.checkFileList("moved.txt");
            ui.click("copy-path");
            ui.expectCopy(wide.resolve("Group-9/moved.txt").toString());
        });
    }
}
