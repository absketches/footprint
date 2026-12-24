package footprint.core;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Immutable metadata for one observation. */
public final class Scan {
    public static final Path ROOT = Path.of(""); // Empty path relative to the selected folder
    private static final int MEMORY_CHECK_INTERVAL = 4096; // Bound growth between heap checks

    public record Volume(long capacity, long usable) {}

    public record Gap(Path path, String reason) {}

    public enum Exclusion {
        SYMBOLIC_LINK,
        SPECIAL_FILE
    }

    public record Excluded(Path path, Exclusion kind) {}

    private final Path root; // Selected folder on disk or demo root
    private final Instant time; // Reference instant for modification ages
    private final Volume volume; // Capacity and usable space at scan time
    private final FolderTree tree; // Shared index for all views

    private final Map<Category, Long> totals; // Allocated bytes per file type
    private final Map<Category, Long> unmeasured; // File counts without an allocation reading

    private final List<Gap> gaps; // Bounded examples of incomplete coverage
    private final Map<String, Long> gapCounts; // All gaps grouped by reason
    private final Map<Exclusion, Long> exclusionCounts; // Intentional omissions by kind
    private final List<Excluded> exclusionExamples; // Sample paths for the exclusions dialog
    private final List<Path> unmeasuredExamples; // Sample paths with unknown disk usage
    private final boolean rootGap; // A scan-wide gap affects every folder

    private Scan(Builder b, Instant time, Volume volume, ScanBudget budget) {
        root = b.root;
        this.time = time;
        this.volume = volume;
        gaps = List.copyOf(b.gaps);
        gapCounts = Collections.unmodifiableMap(new LinkedHashMap<>(b.gapCounts));
        exclusionCounts = Collections.unmodifiableMap(new EnumMap<>(b.exclusionCounts));
        exclusionExamples = List.copyOf(b.exclusionExamples);
        rootGap = b.rootGap;
        tree = b.tree.build(budget);

        var sizes = new EnumMap<Category, Long>(Category.class);
        var missing = new EnumMap<Category, Long>(Category.class);
        var examples = new ArrayList<Path>();
        int classified = 0;
        for (var item : tree.entries()) {
            budget.checkCancelled();
            if (item.folder()) {
                continue;
            }
            if (item.unmeasured() > 0) {
                missing.merge(item.category(), 1L, Long::sum);
                if (examples.size() < 10) {
                    examples.add(item.path());
                }
            } else if (item.visible()) {
                sizes.merge(item.category(), item.allocatedBytes(), Math::addExact);
            } else {
                continue;
            }
            // Paths may retain decoded names as category totals are computed.
            if (++classified == MEMORY_CHECK_INTERVAL) {
                budget.require(0);
                classified = 0;
            }
        }

        var ranked = new LinkedHashMap<Category, Long>();
        sizes.entrySet().stream()
                .sorted(Map.Entry.comparingByValue(Comparator.reverseOrder()))
                .forEachOrdered(e -> ranked.put(e.getKey(), e.getValue()));
        totals = Collections.unmodifiableMap(ranked);
        unmeasured = Collections.unmodifiableMap(missing);
        unmeasuredExamples = List.copyOf(examples);
    }

    public Path root() {
        return root;
    }

    public Instant time() {
        return time;
    }

    public Volume volume() {
        return volume;
    }

    public Entry total() {
        return tree.get(ROOT);
    }

    public Entry get(Path path) {
        return tree.get(path);
    }

    public Collection<Entry> entries() {
        return tree.entries();
    }

    /** Visible children, ordered by descending disk usage and then by location. */
    public List<Entry> children(Path path) {
        return tree.children(path);
    }

    public List<Entry> folders(Path path) {
        return tree.folders(path);
    }

    public boolean hasObservedChildren(Path path) {
        return tree.hasChildren(path);
    }

    public Map<Category, Long> totals() {
        return totals;
    }

    public long unmeasured(Category category) {
        return unmeasured.getOrDefault(category, 0L);
    }

    public List<Path> unmeasuredExamples() {
        return unmeasuredExamples;
    }

    public boolean hasGaps(Path folder) {
        return rootGap || tree.incomplete(folder);
    }

    public boolean partial(Path path) {
        if (hasGaps(path)) {
            return true;
        }
        var item = get(path);
        return item != null && item.unmeasured() > 0;
    }

    public boolean hasExclusions(Path folder) {
        return tree.hasExclusions(folder);
    }

    public List<Gap> gaps() {
        return gaps;
    }

    public Map<String, Long> gapCounts() {
        return gapCounts;
    }

    public long missed() {
        return gapCounts.values().stream().mapToLong(Long::longValue).sum();
    }

    public Map<Exclusion, Long> exclusionCounts() {
        return exclusionCounts;
    }

    public long excluded() {
        return exclusionCounts.values().stream().mapToLong(Long::longValue).sum();
    }

    public List<Excluded> exclusionExamples() {
        return exclusionExamples;
    }

    static final class Builder {
        private final Path root; // Base for relative entry paths
        private final ScanBudget budget; // Shared by discovery and indexing
        private final FolderTree.Builder tree = new FolderTree.Builder(); // Index under construction
        private int steps; // Discovery steps since the last heap check

        private final List<Gap> gaps = new ArrayList<>(); // Up to 50 paths for the report
        private final Map<String, Long> gapCounts = new LinkedHashMap<>(); // All gaps in first-seen order
        private final EnumMap<Exclusion, Long> exclusionCounts = new EnumMap<>(Exclusion.class); // All exclusions
        private final List<Excluded> exclusionExamples = new ArrayList<>(); // Up to 10 excluded paths
        private boolean rootGap; // The whole scan is incomplete

        Builder(Path root) {
            this(root, ScanBudget.DEFAULT);
        }

        Builder(Path root, ScanBudget budget) {
            this.root = root;
            this.budget = budget;
        }

        void checkMemory() {
            if (++steps == MEMORY_CHECK_INTERVAL) {
                steps = 0;
                budget.require(indexBytes());
            }
        }

        void folder(Path path, Instant modified) {
            tree.folder(path, modified);
            checkMemory();
        }

        void file(Path path, Instant modified, long bytes) {
            file(path, modified, Allocation.measured(bytes, 1, null));
        }

        void file(Path path, Instant modified, Allocation allocation) {
            tree.file(path, modified, allocation);
            checkMemory();
        }

        long indexBytes() {
            return tree.indexBytes();
        }

        void exclude(Path path, Exclusion kind) {
            checkMemory();
            tree.markExclusion(path);
            exclusionCounts.merge(kind, 1L, Long::sum);
            if (exclusionExamples.size() < 10) {
                exclusionExamples.add(new Excluded(path, kind));
            }
        }

        void skip(Path path, String reason) {
            checkMemory();
            if (path.equals(ROOT)) {
                rootGap = true;
            } else {
                tree.markIncomplete(path);
            }
            long count = gapCounts.merge(reason, 1L, Long::sum);
            if (gaps.size() < 50) {
                gaps.add(new Gap(path, reason));
            } else if (count == 1 || path.getNameCount() == 1) {
                // Preserve one example per reason and prefer paths directly under the selected folder.
                var seen = new HashSet<String>();
                for (int i = 0; i < gaps.size(); i++) {
                    if (!seen.add(gaps.get(i).reason()) && (count == 1 || gaps.get(i).path().getNameCount() > 1)) {
                        gaps.set(i, new Gap(path, reason));
                        break;
                    }
                }
            }
        }

        Scan build(Instant time, Volume volume) {
            budget.require(indexBytes());
            var scan = new Scan(this, time, volume, budget);
            budget.require(0);
            return scan;
        }
    }
}
