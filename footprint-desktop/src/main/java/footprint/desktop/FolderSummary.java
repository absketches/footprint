package footprint.desktop;

import footprint.core.Entry;
import footprint.core.Scan;
import javafx.geometry.Insets;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.util.Locale;

import static footprint.desktop.Ui.count;
import static footprint.desktop.Ui.label;
import static footprint.desktop.Ui.row;
import static footprint.desktop.Ui.size;
import static footprint.desktop.Ui.tooltip;

/** The totals and coverage notes above a folder. */
final class FolderSummary {
    private FolderSummary() {
    }

    static final String DISK_HELP = "The filesystem reports allocated bytes. Hard links share one allocation, "
            + "assigned to the first measured path in name order. Clones can still share blocks. "
            + "This total cannot predict how much space deleting files would free.";

    static VBox display(HBox path, Scan scan, Entry folder) {
        long bytes = folder.allocatedBytes();
        var location = folder.path();
        boolean partial = scan.partial(location);
        boolean known = folder.visible() || !partial;
        var value = label(known ? size(bytes) : "Unknown", "metric");
        value.setId("folder-size");
        if (known) {
            tooltip(value, String.format(Locale.US, "%,d bytes on disk", bytes));
        }
        var title = label("Size on disk", "sub");
        tooltip(title, DISK_HELP);
        var totals = row(9, value, title, label("·", "sub"), label(count(folder.files()), "sub"));
        var top = new VBox(5, path, totals);
        top.setPadding(new Insets(16, 24, 13, 24));
        if (partial) {
            boolean skipped = scan.hasGaps(location);
            String reason = skipped ? "Skipped items may contain more data." : "";
            if (folder.unmeasured() > 0) {
                if (skipped) {
                    reason += " ";
                }
                reason += "Size on disk unavailable for " + count(folder.unmeasured()) + ".";
            }
            note(top, "partial", "Partial scan · " + reason);
        }
        if (folder.sharedPaths() > 0) {
            String links = String.format(Locale.US, "%,d hard link", folder.sharedPaths())
                    + (folder.sharedPaths() == 1 ? "" : "s");
            note(top, "shared-links", links + " hidden · Counted at another path in this scan.");
        }
        return top;
    }

    private static void note(VBox parent, String id, String text) {
        var label = label(text, "muted");
        label.setId(id);
        label.setWrapText(true);
        parent.getChildren().add(label);
    }
}
