package footprint.desktop;

import footprint.core.Scan;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContentDisplay;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;

import java.util.Locale;
import java.util.stream.Collectors;

import static footprint.core.Scan.ROOT;
import static footprint.desktop.Ui.Icon.CHECK;
import static footprint.desktop.Ui.Icon.FOLDER;
import static footprint.desktop.Ui.Icon.INFO;
import static footprint.desktop.Ui.Icon.REFRESH;
import static footprint.desktop.Ui.Icon.SHIELD;
import static footprint.desktop.Ui.MINT;
import static footprint.desktop.Ui.SOFT;
import static footprint.desktop.Ui.brand;
import static footprint.desktop.Ui.button;
import static footprint.desktop.Ui.count;
import static footprint.desktop.Ui.icon;
import static footprint.desktop.Ui.label;
import static footprint.desktop.Ui.row;
import static footprint.desktop.Ui.rule;
import static footprint.desktop.Ui.singleLine;
import static footprint.desktop.Ui.size;
import static footprint.desktop.Ui.spacer;
import static footprint.desktop.Ui.stamp;
import static footprint.desktop.Ui.tooltip;

/** Header, status bar and coverage dialogs for the current observation. */
record ScanInfo(FootprintApp app, Scan scan, boolean demo, Runnable rescan, ItemActions actions) {
    HBox header() {
        var rootName = singleLine(scan.root().getFileName());
        var brand = button("", null, "logo", app::home);
        brand.setGraphic(brand());
        brand.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        brand.setAccessibleText("Footprint home");
        tooltip(brand, "Return home and clear this session");
        brand.setPrefWidth(200);
        brand.setAlignment(Pos.CENTER_LEFT);
        var title = label(rootName, "scope");
        title.setMinWidth(0);
        title.setMaxWidth(230);
        tooltip(title, singleLine(scan.root()));
        actions.attach(title, scan.total());
        var header = row(13, brand, rule(true), icon(FOLDER, 19, SOFT), title);
        header.getStyleClass().add("header");
        if (demo) {
            header.getChildren().add(label("Demo", "badge"));
        }
        header.getChildren().addAll(spacer());
        if (!scan.partial(ROOT)) {
            header.getChildren()
                    .add(row(6, icon(CHECK, 16, MINT), label("Scanned  " + stamp(scan.time()), "muted")));
        } else {
            String summary = scan.missed() == 0 ? "Partial scan"
                    : String.format(Locale.US, "Partial scan · %,d skipped", scan.missed());
            var skipped = button(summary,
                    INFO, "warning", this::coverage);
            skipped.setMinWidth(Region.USE_PREF_SIZE);
            skipped.setId("coverage");
            tooltip(skipped, "See which sizes are missing and why.");
            header.getChildren().add(skipped);
        }
        if (!demo) {
            header.getChildren().add(rescanButton());
        }
        header.getChildren().add(button("Choose folder", FOLDER, "primary", app::choose));
        return header;
    }

    private Button rescanButton() {
        var b = button("Rescan", REFRESH, "outline", rescan);
        b.setId("rescan");
        tooltip(b, "Scan this folder and its subfolders again and clear the selection.");
        return b;
    }

    private void coverage() {
        String counts = scan.gapCounts().entrySet().stream()
                .map(e -> String.format(Locale.US, "%,d   %s", e.getValue(), e.getKey()))
                .collect(Collectors.joining("\n"));
        String skipped = scan.gaps().stream()
                .map(g -> singleLine(g.path().equals(ROOT) ? scan.root().getFileName() : g.path())
                        + "  —  " + g.reason())
                .collect(Collectors.joining("\n"));
        var detail = new StringBuilder("Totals include only files with a measured size on disk.");
        long missing = scan.total().unmeasured();
        if (missing > 0) {
            var examples = scan.unmeasuredExamples();
            detail.append("\n\nSize on disk unavailable for ").append(count(missing)).append(".")
                    .append(missing > examples.size() ? "\nExample paths" : "\nPaths");
            examples.forEach(path -> detail.append("\n").append(singleLine(path)));
        }
        if (scan.missed() > 0) {
            detail.append("\n\nSkipped folders can contain additional files.\n\n").append(counts)
                    .append("\n\n")
                    .append(scan.missed() > scan.gaps().size() ? "Sample of affected paths" : "Affected paths")
                    .append("\n").append(skipped);
        }
        app.message("Partial scan", detail.toString());
    }

    private static String exclusionName(Scan.Exclusion kind, long count) {
        return switch (kind) {
            case SYMBOLIC_LINK -> count == 1 ? "Symbolic link" : "Symbolic links";
            case SPECIAL_FILE -> count == 1 ? "Special file" : "Special files";
        };
    }

    private void exclusions() {
        String counts = scan.exclusionCounts().entrySet().stream()
                .map(e -> String.format(Locale.US, "%,d   %s", e.getValue(),
                        exclusionName(e.getKey(), e.getValue())))
                .collect(Collectors.joining("\n"));
        String examples = scan.exclusionExamples().stream()
                .map(e -> singleLine(e.path()) + "  —  " + exclusionName(e.kind(), 1))
                .collect(Collectors.joining("\n"));
        app.message("Excluded from file totals",
                "Footprint excludes symbolic links and special files. "
                        + "This avoids counting targets twice or scanning outside the chosen folder.\n\n"
                        + counts + "\n\n"
                        + (scan.excluded() > scan.exclusionExamples().size() ? "Example paths" : "Paths")
                        + "\n" + examples);
    }

    HBox status() {
        var status = row(8, icon(SHIELD, 15, MINT), label("Read-only", "muted"),
                label("  ·  ", "muted"), label(demo ? "Synthetic data" : "In memory", "muted"));
        status.getStyleClass().add("status");
        if (scan.excluded() > 0) {
            var excluded = button(String.format(Locale.US, "%,d excluded", scan.excluded()), INFO, "link",
                    this::exclusions);
            excluded.setId("exclusions");
            tooltip(excluded, "See links and special files intentionally excluded from totals.");
            status.getChildren().addAll(label("  ·  ", "muted"), excluded);
        }
        status.getChildren().addAll(spacer(), actions.feedback(), spacer());
        if (scan.volume() != null) {
            var v = scan.volume();
            status.getChildren()
                    .add(label("Volume   " + size(v.usable()) + " usable of " + size(v.capacity()), "muted"));
        } else if (demo) {
            status.getChildren().add(label("No personal files scanned", "muted"));
        }
        return status;
    }
}
