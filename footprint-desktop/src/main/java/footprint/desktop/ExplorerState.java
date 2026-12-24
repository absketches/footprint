package footprint.desktop;

import footprint.core.Entry;
import footprint.core.Scan;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.List;

/** Only a new scan or a user-initiated search selects the first item. */
record ExplorerState(Mode mode, Path scope, FileQuery query, boolean list, Entry selected,
        boolean selectFirstMatch) {
    enum Mode {
        SPACE,
        TIME;

        String modified(Instant at) {
            return this == TIME ? Ui.stamp(at) : Ui.date(at);
        }
    }

    static ExplorerState initial(Scan scan) {
        var items = scan.children(Scan.ROOT);
        return new ExplorerState(Mode.SPACE, Scan.ROOT, FileQuery.NONE, false,
                items.isEmpty() ? null : items.getFirst(), false);
    }

    ExplorerState refreshed(Scan scan, String text) {
        var folder = scan.get(scope);
        var path = folder != null && folder.folder() ? folder.path() : Scan.ROOT;
        return new ExplorerState(mode, path, new FileQuery(text, filter()), list, null, false);
    }

    ExplorerState select(Entry item) {
        return new ExplorerState(mode, scope, query, list, item, false);
    }

    ExplorerState results(List<Entry> matches) {
        return select(selectFirstMatch && !matches.isEmpty() ? matches.getFirst() : null);
    }

    boolean grouped() {
        return mode == Mode.TIME && query.empty();
    }

    boolean oldestFirst() {
        return mode == Mode.TIME && (query.empty() || filter().category() != null);
    }

    List<Entry> rows(FileQuery.Matches matches) {
        return oldestFirst() ? matches.byTime() : matches.bySize();
    }

    int selectedRow(List<Entry> entries) {
        return selected == null ? -1 : rowOf(selected, entries);
    }

    int rowOf(Entry item, List<Entry> entries) {
        int row = Collections.binarySearch(entries, item,
                oldestFirst() ? FileQuery.OLDEST_FIRST : Entry.BY_SIZE);
        return row < 0 ? -1 : row;
    }

    ExplorerState tab(Mode next) {
        return new ExplorerState(next, scope, query, list, selected, selectFirstMatch);
    }

    ExplorerState folder(Path next) {
        return new ExplorerState(mode, next, FileQuery.NONE, list, null, false);
    }

    ExplorerState containing(Entry file) {
        // The Space map can group a small file under Other items. Time always shows it individually.
        return new ExplorerState(mode, file.parent(), FileQuery.NONE, mode == Mode.SPACE || list, file, false);
    }

    Filter filter() {
        return query.filter();
    }

    ExplorerState search(FileQuery next) {
        if (query.sameSearch(next)) {
            return this;
        }
        return new ExplorerState(mode, scope, next, list, null, !next.empty());
    }

    ExplorerState asList(boolean next) {
        return new ExplorerState(mode, scope, query, next, selected, selectFirstMatch);
    }
}
