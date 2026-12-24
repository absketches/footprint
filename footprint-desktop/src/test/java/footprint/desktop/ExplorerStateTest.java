package footprint.desktop;

import footprint.core.Category;
import footprint.core.Demo;
import footprint.core.Scan;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static footprint.desktop.ExplorerState.Mode.TIME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExplorerStateTest {
    private static final Scan SCAN = Demo.scan(); // Shared read-only demo data

    @Test
    void refreshKeepsTheViewButSearchCompletionCannotSelectAReplacement() {
        var folder = Path.of("Pictures");
        var filter = new Filter(Category.VIDEO, Filter.Minimum.MB, null);
        var search = ExplorerState.initial(SCAN).folder(folder).asList(true)
                .search(new FileQuery("Road TRIPS", filter));
        var matches = search.query().search(SCAN);
        var selected = search.results(search.rows(matches)).tab(TIME);
        var dated = selected.rows(matches);
        assertSame(matches.bySize().getFirst(), dated.get(selected.selectedRow(dated)));

        var refreshed = selected.refreshed(SCAN, " road trips ");
        assertEquals(folder, refreshed.scope());
        assertEquals(TIME, refreshed.mode());
        assertTrue(refreshed.list());
        assertEquals(new FileQuery(" road trips ", filter), refreshed.query());
        assertNull(refreshed.selected());
        assertNull(refreshed.results(dated).selected());
        assertSame(refreshed, refreshed.search(search.query()));
    }

    @Test
    void containingFolderClearsSearchAndMissingFoldersReturnToRoot() {
        var view = ExplorerState.initial(SCAN).search(new FileQuery("Road trips 2.mov", Filter.ALL));
        var file = view.query().search(SCAN).bySize().getFirst();
        var containing = view.containing(file);
        assertTrue(containing.query().empty());
        assertTrue(containing.list());
        assertFalse(view.tab(TIME).containing(file).list());
        var siblings = SCAN.children(containing.scope());
        assertSame(file, siblings.get(containing.selectedRow(siblings)));
        assertEquals(Scan.ROOT, containing.folder(Path.of("gone")).refreshed(SCAN, "").scope());
        assertEquals(Scan.ROOT, containing.folder(file.path()).refreshed(SCAN, "").scope());
    }
}
