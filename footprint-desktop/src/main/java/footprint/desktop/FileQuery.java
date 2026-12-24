package footprint.desktop;

import footprint.core.Entry;
import footprint.core.Scan;
import footprint.core.ScanBudget;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static footprint.desktop.CaseFold.key;

/** A worker-side query over immutable, parent-grouped scan entries. */
record FileQuery(String text, Filter filter) {
    static final FileQuery NONE = new FileQuery("", Filter.ALL); // No search text or filters
    static final Comparator<Entry> OLDEST_FIRST = Comparator
            .comparing(Entry::modified, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(Entry.BY_SIZE); // Size breaks equal timestamps

    record Matches(List<Entry> bySize, List<Entry> byTime) {}

    private String term() {
        return key(text.strip());
    }

    boolean sameSearch(FileQuery other) {
        return filter.equals(other.filter) && term().equals(other.term());
    }

    boolean empty() {
        return text.isBlank() && filter.equals(Filter.ALL);
    }

    private enum SiblingMatch {
        ALL, NONE, NAME_CONTAINS, NAME_STARTS_WITH;

        boolean matches(Entry entry, String name) {
            return switch (this) {
                case ALL -> true;
                case NONE -> false;
                case NAME_CONTAINS -> nameKey(entry).contains(name);
                case NAME_STARTS_WITH -> name.isEmpty() || nameKey(entry).startsWith(name);
            };
        }
    }

    private static String folderKey(Path path) {
        // Unix paths cache their decoded strings. Decode a temporary subpath
        // so the index doesn't retain copies of every shared prefix.
        return key(path.subpath(0, path.getNameCount()).toString());
    }

    private static String nameKey(Entry entry) {
        // File names were already decoded when computing category totals.
        return entry.folder() ? folderKey(entry.component()) : key(entry.name());
    }

    private static SiblingMatch matchParent(Path parent, String term, String parentSuffix) {
        if (parentSuffix == null) {
            for (var component : parent) {
                if (key(component.toString()).contains(term)) {
                    return SiblingMatch.ALL;
                }
            }
            return SiblingMatch.NAME_CONTAINS;
        }
        if (parent.equals(Scan.ROOT)) {
            return SiblingMatch.NONE;
        }
        // In "folder/file" a search for "/fi" only needs the child's name.
        if (parentSuffix.isEmpty() && parent.getNameCount() == 1) {
            return SiblingMatch.NAME_STARTS_WITH;
        }

        String directory = folderKey(parent);
        if (directory.contains(term)) {
            return SiblingMatch.ALL;
        }
        // A match crossing into the child must align at the term's last separator.
        return directory.endsWith(parentSuffix) ? SiblingMatch.NAME_STARTS_WITH : SiblingMatch.NONE;
    }

    Matches search(Scan scan) {
        String term = term();
        int split = term.lastIndexOf(scan.root().getFileSystem().getSeparator());
        // A leading separator matches any non-root parent. A bare name has no parent constraint.
        String parentSuffix = split < 0 ? null : term.substring(0, split);
        String name = term.substring(split + 1);
        var matches = new ArrayList<Entry>();
        Path parent = null;
        SiblingMatch siblings = SiblingMatch.ALL;
        for (var entry : scan.entries()) {
            ScanBudget.DEFAULT.checkCancelled();
            if (entry == scan.total() || !filter.matches(entry, scan.time())) {
                continue;
            }
            if (!term.isEmpty() && parent != entry.parent()) {
                parent = entry.parent();
                siblings = matchParent(parent, term, parentSuffix);
            }
            if (siblings.matches(entry, name)) {
                matches.add(entry);
            }
        }
        matches.sort(ScanBudget.DEFAULT.interruptible(Entry.BY_SIZE));
        if (filter.category() == null || matches.size() < 2) {
            return new Matches(matches, matches);
        }

        // Sort references on the worker so switching tabs never blocks the UI on a large result.
        var byTime = new ArrayList<>(matches);
        byTime.sort(ScanBudget.DEFAULT.interruptible(OLDEST_FIRST));
        return new Matches(matches, byTime);
    }
}
