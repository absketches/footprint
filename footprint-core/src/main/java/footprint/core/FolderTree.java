package footprint.core;

import java.nio.file.Path;
import java.time.Instant;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Compressed sparse row adjacency. Each folder has a dense ID and a contiguous
 * range of children. Only folder keys persist in this map. All orderings share entries.
 */
final class FolderTree {
    private final Map<Path, Integer> ids; // Dense folder IDs keyed by relative path
    private final int[] offsets; // Child range boundaries for each folder
    private final int[] folderOffsets; // Boundaries in the folders-only list
    private final Entry[] byName; // Direct children ordered for path lookup
    private final Entry root; // The only entry without a parent folder

    private final BitSet incomplete; // Folders with gaps anywhere in their subtree
    private final BitSet exclusions; // Folders with directly excluded children

    private final List<Entry> bySize; // Sibling ranges for the map and list
    private final List<Entry> folders; // Size-ordered subfolders for the sidebar

    private static final Comparator<Entry> NAME = Comparator.comparing(Entry::component); // Sibling lookup order

    private static final class Folder {
        final int id; // Index into both offset arrays
        final Path path; // Relative to the scan root
        final Entry entry; // Folder metadata before aggregation
        int children; // Direct files and folders
        int subfolders; // Direct folders only

        Folder(int id, Path path, Entry entry) {
            this.id = id;
            this.path = path;
            this.entry = entry;
        }
    }

    static final class Builder {
        private final LinkedHashMap<Path, Folder> folders = new LinkedHashMap<>(); // Parents precede children
        private final List<Entry> files = new ArrayList<>(); // Stable positions for hard link ownership
        private final BitSet incomplete = new BitSet(); // Direct gaps before propagation
        private final BitSet exclusions = new BitSet(); // Direct exclusions per folder
        private final Map<Object, Integer> hardLinks = new HashMap<>(); // Index of the path charged for each file

        // A listing may fail after the folder itself was registered.
        void markIncomplete(Path path) {
            var folder = folders.get(path);
            if (folder == null) {
                folder = parent(path.getParent());
            }
            incomplete.set(folder.id);
        }

        // Only direct exclusions distinguish an empty folder from one containing only links.
        void markExclusion(Path path) {
            exclusions.set(parent(path.getParent()).id);
        }

        private Folder parent(Path path) {
            var folder = folders.get(path == null ? Scan.ROOT : path);
            if (folder == null) {
                throw new IllegalArgumentException("Unregistered parent folder");
            }
            return folder;
        }

        void file(Path path, Instant modified, Allocation allocation) {
            var folder = parent(path.getParent());
            folder.children++;
            var item = Entry.file(folder.path, path.getFileName(), modified, allocation);
            if (allocation.linkKey() != null) {
                item = assignLink(allocation.linkKey(), item);
            }
            files.add(item);
        }

        // The first measured name in path order owns the blocks, regardless of traversal order.
        private Entry assignLink(Object key, Entry item) {
            Integer index = hardLinks.putIfAbsent(key, files.size());
            if (index == null) {
                return item;
            }
            Entry owner = files.get(index);
            if (owner.path().compareTo(item.path()) < 0) {
                return item.shared();
            }
            files.set(index, owner.shared());
            hardLinks.put(key, files.size());
            return item;
        }

        void folder(Path path, Instant modified) {
            Path directory = Scan.ROOT;
            if (!path.equals(Scan.ROOT)) {
                Folder parent = parent(path.getParent());
                directory = parent.path;
                parent.children++;
                parent.subfolders++;
            }
            var item = new Entry(directory, path.getFileName(), true, 0, modified, 0, 0, 0);
            if (folders.putIfAbsent(path, new Folder(folders.size(), path, item)) != null) {
                throw new IllegalArgumentException("Duplicate folder");
            }
        }

        // Reserve space for ordering arrays, sorting and folder aggregates.
        long indexBytes() {
            return 24L * files.size() + 240L * folders.size();
        }

        FolderTree build(ScanBudget budget) {
            return new FolderTree(this, budget);
        }
    }

    private FolderTree(Builder input, ScanBudget budget) {
        ids = HashMap.newHashMap(input.folders.size());
        incomplete = (BitSet) input.incomplete.clone();
        exclusions = (BitSet) input.exclusions.clone();
        offsets = new int[input.folders.size() + 1];
        folderOffsets = new int[offsets.length];
        for (var folder : input.folders.values()) {
            budget.checkCancelled();
            ids.put(folder.path, folder.id);
            folderOffsets[folder.id + 1] = folderOffsets[folder.id] + folder.subfolders;
            offsets[folder.id + 1] = Math.addExact(offsets[folder.id], folder.children);
        }
        byName = new Entry[offsets[ids.size()]];
        int[] next = offsets.clone();
        var nameOrder = budget.interruptible(NAME);
        for (var file : input.files) {
            budget.checkCancelled();
            int parent = ids.get(file.parent());
            byName[next[parent]++] = file;
        }

        // Every parent was registered before its descendants. Reverse insertion
        // order therefore completes each child before adding it to its parent.
        Entry total = null;
        for (var folder : input.folders.reversed().values()) {
            budget.checkCancelled();
            int start = offsets[folder.id];
            int end = offsets[folder.id + 1];
            Arrays.sort(byName, start, end, nameOrder);
            Entry item = aggregate(folder.entry, start, end, budget);
            if (folder.path.equals(Scan.ROOT)) {
                total = item;
            } else {
                int parent = ids.get(item.parent());
                if (incomplete.get(folder.id)) {
                    incomplete.set(parent);
                }
                byName[next[parent]++] = item;
            }
        }
        root = total;
        var sorted = byName.clone();
        var directories = new ArrayList<Entry>(folderOffsets[ids.size()]);
        var sizeOrder = budget.interruptible(Entry.BY_SIZE);
        for (int id = 0; id < ids.size(); id++) {
            budget.checkCancelled();
            Arrays.sort(sorted, offsets[id], offsets[id + 1], sizeOrder);
            for (int i = offsets[id]; i < offsets[id + 1]; i++) {
                budget.checkCancelled();
                if (sorted[i].folder()) {
                    directories.add(sorted[i]);
                }
            }
        }
        bySize = Collections.unmodifiableList(Arrays.asList(sorted));
        folders = Collections.unmodifiableList(directories);
    }

    private Entry aggregate(Entry folder, int from, int to, ScanBudget budget) {
        long count = 0;
        long allocated = 0;
        long unknown = 0;
        long shared = 0;
        for (int i = from; i < to; i++) {
            budget.checkCancelled();
            var child = byName[i];
            if (i > from && byName[i - 1].component().equals(child.component())) {
                throw new IllegalArgumentException("Duplicate child");
            }
            count = Math.addExact(count, child.files());
            allocated = Math.addExact(allocated, child.allocatedBytes());
            unknown = Math.addExact(unknown, child.unmeasured());
            shared = Math.addExact(shared, child.sharedPaths());
        }
        return new Entry(folder.parent(), folder.component(), true, count, folder.modified(),
                allocated, unknown, shared);
    }

    Entry get(Path path) {
        if (path.equals(Scan.ROOT)) {
            return root;
        }
        Path parent = path.getParent();
        return find(parent == null ? Scan.ROOT : parent, path.getFileName());
    }

    private Entry find(Path parent, Path component) {
        Integer id = ids.get(parent);
        if (id == null) {
            return null;
        }
        int lo = offsets[id];
        int hi = offsets[id + 1] - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            var item = byName[mid];
            int order = item.component().compareTo(component);
            if (order < 0) {
                lo = mid + 1;
            } else if (order > 0) {
                hi = mid - 1;
            } else {
                return item;
            }
        }
        return null;
    }

    List<Entry> entries() {
        return new AbstractList<>() {
            @Override
            public int size() {
                return byName.length + (root == null ? 0 : 1);
            }

            @Override
            public Entry get(int i) {
                Objects.checkIndex(i, size());
                return i == 0 ? root : byName[i - 1];
            }
        };
    }

    boolean incomplete(Path folder) {
        Integer id = ids.get(folder);
        return id != null && incomplete.get(id);
    }

    boolean hasExclusions(Path folder) {
        Integer id = ids.get(folder);
        return id != null && exclusions.get(id);
    }

    boolean hasChildren(Path folder) {
        Integer id = ids.get(folder);
        return id != null && offsets[id] < offsets[id + 1];
    }

    List<Entry> children(Path folder) {
        return visible(folder, bySize, offsets);
    }

    List<Entry> folders(Path folder) {
        return visible(folder, folders, folderOffsets);
    }

    // Hidden entries sort last. Bound the visible range without copying it or scanning a wide folder.
    private List<Entry> visible(Path folder, List<Entry> sorted, int[] starts) {
        Integer id = ids.get(folder);
        if (id == null) {
            return List.of();
        }
        int start = starts[id];
        int end = starts[id + 1];
        if (start == end || sorted.get(end - 1).visible()) {
            return sorted.subList(start, end);
        }
        int lo = start;
        int hi = end;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (sorted.get(mid).visible()) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        return sorted.subList(start, lo);
    }
}
