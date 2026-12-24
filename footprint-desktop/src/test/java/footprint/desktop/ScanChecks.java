package footprint.desktop;

import footprint.core.Entry;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Generated filesystem cases for allocation, coverage and refresh. */
final class ScanChecks {
    private ScanChecks() {
    }

    private static void checkReadableLabel(Node row, String text) {
        for (var node : row.lookupAll(".label")) {
            if (node instanceof Label label && text.equals(label.getText()) && !label.isTextTruncated()) {
                return;
            }
        }
        throw new AssertionError("Missing or truncated label: " + text);
    }

    static void sparseFixture(Preview ui, Path workspace) throws IOException {
        var sample = Files.createDirectory(workspace.resolve("Allocation"));
        var vm = Files.createDirectories(sample.resolve("Library/VM"));
        try (var file = FileChannel.open(vm.resolve("Docker.raw"), StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE)) {
            file.position(8_999_999_999L);
            file.write(ByteBuffer.wrap(new byte[] {1}));
        }
        var desktop = Files.createDirectory(sample.resolve("Desktop"));
        Files.write(desktop.resolve("video.mov"), new byte[128 * 1024]);
        for (int i = 0; i < 105; i++) {
            Files.createFile(desktop.resolve(i + ".txt"));
        }
        ui.scan(sample);
        ui.until(() -> ui.hasLabel("Allocation") && ui.present("storage-map"));
        ui.step(() -> {
            ui.checkLabel("Size on disk");
            ui.checkLabel("Disk images");
            ui.checkLabel("2 files");
            if (ui.hasLabel("Images") || ui.folderSize().contains("GB")) {
                throw new AssertionError("Wrong allocation or type");
            }
            ui.capture("disk-usage");
            ui.typeButton("Disk images").fire();
        });
        ui.until(() -> ui.hasLabel("1 match"));
        ui.step(() -> ui.checkFileList("Docker.raw"));
        ui.filterAtLeastOneGB();
        ui.until(() -> ui.hasLabel("0 matches"));
        ui.step(() -> {
            ui.checkLabel("No selection");
            if (ui.present("reveal") || ui.present("copy-path") || ui.present("copy-name")
                    || ui.present("explore")) {
                throw new AssertionError("Previous selection still active after empty search");
            }
            ui.escape();
        });
        ui.until(() -> ui.present("storage-map"));
    }

    static void rescan(Preview ui, Path fixture, boolean checkLinks) {
        ui.scan(fixture);
        ui.until(() -> ui.present("rescan") && ui.hasLabel(fixture.getFileName().toString()));
        if (checkLinks) {
            ui.step(() -> {
                if (ui.present("coverage") || ui.present("partial")) {
                    throw new AssertionError("A symbolic link alone should not cause a partial scan");
                }
                ui.capture("exclusions");
            });
            ui.checkReport("exclusions", "1   Symbolic link", "alias", "Access denied");
        }
        Path added = fixture.resolve("B photo_山 2.jpg");
        ui.step(() -> {
            ui.checkLabel("Size on disk");
            String action = System.getProperty("os.name").startsWith("Mac") ? "Show in Finder" : "Show in folder";
            if (!(ui.lookup("#reveal") instanceof Button reveal) || !action.equals(reveal.getText())) {
                throw new AssertionError("Expected file manager action " + action);
            }
            ui.click("copy-name");
            ui.expectCopy("A.txt");
            ui.click("copy-path");
            ui.expectCopy(fixture.resolve("A.txt").toString());
            var rootTitle = ui.lookup(".header .scope");
            ui.menu(rootTitle, "Copy name");
            ui.expectCopy(fixture.getFileName().toString());
            if (ui.present("storage-map")) {
                ui.menu(ui.lookup("#storage-map"), "Copy full path");
                ui.expectCopy(fixture.resolve("A.txt").toString());
            }
            try {
                Files.write(added, new byte[8192]);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
            ui.click("rescan");
        });
        ui.until(() -> ui.hasLabel("2 files"));
        ui.step(() -> {
            ui.checkNoSelection();
            ui.click("list");
        });
        ui.step(() -> {
            // Request actions on a different row from the selection.
            ui.files().getSelectionModel().selectFirst();
            ui.menu(ui.fileCell(1), "Copy name");
            ui.expectCopy(added.getFileName().toString());
            ui.copyShortcut(ui.files(), false);
            ui.expectCopy(added.toString());
            ui.copyShortcut(ui.lookup(".folder.current"), true);
            ui.expectCopy(added.getFileName().toString());
            ui.checkClearSelection();
            // The selected file will move from the first row to the second.
            try {
                Files.write(added, new byte[8 * 1024 * 1024]);
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
            ui.click("rescan");
        });
        ui.until(() -> ui.firstFileName().equals(added.getFileName().toString()));
        ui.step(() -> {
            ui.checkNoSelection();
            var list = ui.files();
            list.getSelectionModel().selectLast();
            ui.click("copy-path");
            ui.expectCopy(fixture.resolve("A.txt").toString());
            ui.click("list");
        });
        ui.step(() -> {
            var other = (Button) ui.lookup("#other-items");
            if (!other.isVisible() || other.isTextTruncated() || !other.getText().equals("Other items (1)")) {
                throw new AssertionError("Missing or truncated Other items shortcut");
            }
            checkReadableLabel(other.getParent(), "100%");
            other.fire();
            if (!ui.present("files")) {
                throw new AssertionError("Other items did not open the list");
            }
        });
    }

    static void visibleItems(Preview ui, Path workspace) throws IOException {
        // Windows prohibits literal newlines but permits Unicode line separators.
        String newline = workspace.getFileSystem().getSeparator().equals("\\") ? "\u2028" : "\n";
        var root = Files.createDirectory(workspace.resolve("Visibility" + newline.repeat(24) + "test"));
        var shown = Files.createDirectory(root.resolve("Long folder ".repeat(5) + "Cafe\u0301 Straße"));
        var file = Files.write(shown.resolve("re\u0301sume\u0301 ΚΟΣΜΟΣ - annotated copy.txt"), new byte[8192]);
        Files.createFile(shown.resolve("hidden-empty.txt"));
        var hidden = Files.createDirectory(root.resolve("Z"));
        Files.createLink(hidden.resolve("hidden-alias.jpg"), file);

        ui.scan(root);
        ui.until(() -> ui.hasLabel("Visibility" + "↵".repeat(24) + "test") && ui.present("storage-map"));
        ui.step(() -> {
            if (ui.lookup("#storage-map").getLayoutBounds().getHeight() <= 0) {
                throw new AssertionError("A multiline folder name displaced the map");
            }
            ui.menu(ui.lookup(".header .scope"), "Copy name");
            ui.expectCopy(root.getFileName().toString());
            if (ui.hasLabel("Z") || ui.hasLabel("Images") || ui.hasLabel("hidden-empty.txt")) {
                throw new AssertionError("Hidden entries appeared in the sidebar or Largest items");
            }
            var child = (Button) ui.lookup(".child");
            checkReadableLabel(child, ui.folderSize());
            child.fire();
            ui.click("time");
            ui.checkFileList(file.getFileName().toString());
            if (ui.files().getSelectionModel().getSelectedIndex() != 0) {
                throw new AssertionError("Largest items left the nested file without a selected row");
            }
            ui.copyShortcut(ui.files(), false);
            ui.expectCopy(file.toString());
            try {
                Files.write(file, new byte[1024 * 1024]);
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
            ui.click("rescan");
        });
        ui.until(() -> ui.present("folder-size") && ui.folderSize().endsWith("MB"));
        ui.step(() -> {
            ui.checkNoSelection();
            if (!ui.lookup("#time").getStyleClass().contains("on")) {
                throw new AssertionError("Refresh lost the Time tab");
            }
            ui.checkFileList(file.getFileName().toString());
            ui.escape();
            ui.checkFileList(shown.getFileName().toString());
            ui.typeButton("Documents").fire();
        });
        ui.until(() -> ui.hasLabel("1 match"));
        ui.step(() -> {
            ui.checkFileList(file.getFileName().toString());
            var entry = (Entry) ui.files().getItems().getFirst();
            var row = ui.fileCell(0);
            checkReadableLabel(row, Ui.stamp(entry.modified()));
            checkReadableLabel(row, Ui.size(entry.allocatedBytes()));
            ui.submitSearch("RÉSUMÉ ΚΟΣΜΟΣ");
        });
        ui.until(() -> ui.hasLabel("1 match"));
        ui.step(() -> {
            var rows = ui.files().getItems();
            ui.submitSearch(" re\u0301sume\u0301 κοσμοσ ");
            if (ui.files() == null || ui.files().getItems() != rows) {
                throw new AssertionError("Equivalent Unicode spelling replaced the results");
            }
            ui.submitSearch("café STRASSE" + root.getFileSystem().getSeparator() + "résumé κοσμος - annotated copy.txt");
        });
        ui.until(() -> ui.hasLabel("1 match"));
        ui.step(() -> {
            ui.click("copy-path");
            ui.expectCopy(file.toString());
            ui.files().requestFocus();
            ui.escape(); // Search all types, including the hidden .jpg alias.
            if (ui.typeButton("Documents").getStyleClass().contains("current")) {
                throw new AssertionError("Type filter still active");
            }
            ui.search().setText("hidden-");
        });
        ui.until(() -> ui.hasLabel("0 matches"));
        ui.step(() -> {
            ui.click("space");
            ui.checkLabel("0 matches");
            ui.escape();
            ui.files().getSelectionModel().selectFirst();
            ((Button) ui.lookup(".child")).fire();
            ui.click("copy-path");
            ui.expectCopy(file.toString());
            try {
                Files.write(file, new byte[0]);
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
            ui.click("rescan");
        });
        ui.until(() -> ui.hasLabel("No items to show"));
        ui.step(() -> {
            ui.checkNoSelection();
            if (ui.present("files") || ui.present("storage-map") || ui.lookup("#list").isVisible()) {
                throw new AssertionError("Hidden entries left active controls");
            }
        });
    }

    static void partialCoverage(Preview ui, Path workspace) throws IOException {
        var mixed = Files.createDirectory(workspace.resolve("Partial"));
        Files.createSymbolicLink(mixed.resolve("excluded-link"), Path.of("d"));
        var readable = Files.createDirectory(mixed.resolve("readable"));
        Files.write(readable.resolve("observed.txt"), new byte[3]);
        var denied = Files.createDirectory(mixed.resolve("restricted"),
                java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.util.Set.of()));
        if (Files.isReadable(denied)) {
            return;
        }
        ui.scan(mixed);
        ui.until(() -> ui.lookup("#coverage") != null);
        ui.step(() -> {
            if (!ui.present("partial")) {
                throw new AssertionError("Expected incomplete total");
            }
            var row = ui.lookup(".folder.current");
            if (row == null || !row.getAccessibleText().endsWith("(partial)")) {
                throw new AssertionError("Missing coverage warning in sidebar");
            }
        });
        ui.checkReport("coverage", "1   Access denied", "restricted", "excluded-link");
        ui.checkReport("exclusions", "1   Symbolic link", "excluded-link", "Access denied");
        ui.step(() -> ui.click("explore"));
        ui.step(() -> {
            if (ui.present("partial") || !ui.present("coverage")) {
                throw new AssertionError("Wrong subtree coverage");
            }
            ui.checkLabel("1 file");
            try {
                Files.write(readable.resolve("observed.txt"), new byte[1024 * 1024]);
            } catch (IOException ex) {
                throw new RuntimeException(ex);
            }
            ui.click("rescan");
        });
        ui.until(() -> ui.present("folder-size") && ui.folderSize().endsWith("MB"));
        ui.step(() -> {
            if (ui.present("partial") || !ui.present("coverage")) {
                throw new AssertionError("Lost folder on refresh");
            }
        });
    }
}
