package footprint.core;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.FileStore;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** A single metadata traversal. No file contents or symbolic link targets are requested. */
public final class MetadataScanner {
    public record Progress(long files, boolean indexing) {}

    private static final Set<String> LOCAL = Set.of("apfs", "hfs", "ext2", "ext3", "ext4",
            "xfs", "btrfs", "zfs", "tmpfs", "overlay", "exfat", "msdos", "vfat", "f2fs", "ntfs", "ntfs3", "refs",
            "fat", "fat32");

    private final long limit; // Maximum entries including the root
    private final int depth; // Maximum relative path depth

    public MetadataScanner() {
        this.limit = Long.MAX_VALUE;
        this.depth = Integer.MAX_VALUE;
    }

    /** Optional traversal limits for callers that require early termination. */
    public MetadataScanner(int limit, int depth) {
        if (limit < 1 || depth < 1) {
            throw new IllegalArgumentException();
        }
        this.limit = limit;
        this.depth = depth;
    }

    private static boolean supported(FileStore store) {
        return LOCAL.contains(store.type().toLowerCase(java.util.Locale.ROOT));
    }

    private static void checkDirectories(Path base, Path directory, Allocation.Reader reader,
            ScanBudget budget) throws IOException {
        Path part = base;
        for (int i = base.getNameCount(); i < directory.getNameCount(); i++) {
            budget.checkCancelled();
            part = part.resolve(directory.getName(i));
            if (reader instanceof WindowsFiles windows) {
                windows.checkDirectory(part);
            } else if (!Files.isDirectory(part, NOFOLLOW_LINKS)) {
                throw new IOException("Choose a folder without links.");
            }
        }
    }

    // Windows needs its native reader before the first path lookup. The other
    // readers need the verified root and file store before they can be opened.
    record ScanRoot(Path path, FileStore store, Allocation.Reader reader) implements AutoCloseable {
        static ScanRoot open(Path requested, ScanBudget budget) throws IOException {
            budget.checkCancelled();
            // Normalizing link/.. first could select a different tree and hide the link.
            for (var component : requested) {
                if (component.toString().equals("..")) {
                    throw new IOException("Choose a folder without parent traversal (..).");
                }
            }
            requested = requested.toAbsolutePath().normalize();
            var windows = WindowsFiles.WINDOWS ? new WindowsFiles() : null;
            try {
                if (windows != null) {
                    windows.requireLocalDrive(requested);
                }
                checkDirectories(requested.getRoot(), requested, windows, budget);
                var root = requested.toRealPath();
                if (root.getParent() == null) {
                    throw new IOException("Choose a folder inside a local drive.");
                }
                var store = Files.getFileStore(root);
                if (!supported(store)) {
                    throw new IOException("Choose a folder inside a supported local volume.");
                }
                if (windows != null) {
                    windows.selectVolume(root, store);
                    return new ScanRoot(root, store, windows);
                }
                if (!store.equals(Files.getFileStore(root.getParent()))) {
                    throw new IOException("Choose a folder inside a local volume.");
                }
                return new ScanRoot(root, store, Allocation.open(root, store));
            } catch (IOException | RuntimeException | Error failure) {
                if (windows != null) {
                    windows.close();
                }
                throw failure;
            }
        }

        @Override
        public void close() {
            reader.close();
        }
    }

    private static String readFailure(Exception error, String fallback) {
        if (error instanceof AccessDeniedException || error instanceof FileSystemException fse
                && "Operation not permitted".equals(fse.getReason())) {
            return "Access denied";
        }
        return fallback;
    }

    /** Resolve an explicit reveal request without following links or crossing a mount. */
    public static Path location(Scan scan, Entry item) throws IOException {
        Path target = ItemPaths.of(scan, item).fullPath();
        if (target == null) {
            throw new IOException("Cannot represent this location.");
        }
        try (var root = ScanRoot.open(scan.root(), ScanBudget.DEFAULT)) {
            var reader = root.reader();
            checkDirectories(scan.root(), target.getParent(), reader, ScanBudget.DEFAULT);
            var attrs = reader.attributes(target);
            if (item.folder() ? !attrs.isDirectory() : !attrs.isRegularFile()) {
                throw new IOException("Location unavailable.");
            }
            if (!reader.sameMountForReveal(root.store(), target)) {
                throw new IOException("Unsupported location.");
            }
        }
        return target;
    }

    public Scan scan(Path selected, Consumer<Progress> progress) throws IOException {
        return scan(selected, ScanBudget.DEFAULT, progress);
    }

    /** Both thread interruption and the supplied signal cancel any phase of this scan. */
    public Scan scan(Path selected, BooleanSupplier cancelled, Consumer<Progress> progress) throws IOException {
        return scan(selected, new ScanBudget(cancelled), progress);
    }

    private Scan scan(Path selected, ScanBudget budget, Consumer<Progress> progress) throws IOException {
        Scan.Builder result;
        FileStore store;
        try (var root = ScanRoot.open(selected, budget)) {
            store = root.store();
            result = new Scan.Builder(root.path(), budget);
            new Traversal(root, result, budget).walk(progress);
        }
        budget.checkCancelled();
        Scan.Volume volume = null;
        try {
            volume = new Scan.Volume(store.getTotalSpace(), store.getUsableSpace());
        } catch (IOException | UnsupportedOperationException ignored) {
            // Volume capacity is optional and unrelated to the observed size.
        }
        return result.build(Instant.now(), volume);
    }

    // Only the walk owns the queue and visited keys. Release them before building the index.
    private final class Traversal {
        private final Path root; // Base path for relative names
        private final FileStore store; // Volume containing the root
        private final Allocation.Reader reader; // Platform-specific metadata reader
        private final Scan.Builder result; // Entries and diagnostics collected so far
        private final ScanBudget budget; // Shared cancellation and memory checks

        private final ArrayDeque<Path> pending = new ArrayDeque<>(); // Directories waiting for a depth-first visit
        private final Set<Object> directories = new HashSet<>(); // Directory identities already visited
        private long visited = 1; // Entry count starts with the root
        private long files; // Regular files reported to the progress listener
        private long lastReport; // Monotonic time of the last progress update

        Traversal(ScanRoot source, Scan.Builder result, ScanBudget budget) {
            root = source.path();
            store = source.store();
            reader = source.reader();
            this.result = result;
            this.budget = budget;
        }

        void walk(Consumer<Progress> progress) throws IOException {
            budget.checkCancelled();
            pending.push(root);
            progress.accept(new Progress(0, false));
            lastReport = System.nanoTime();
            while (!pending.isEmpty()) {
                budget.checkCancelled();
                var dir = pending.pop();
                try {
                    list(dir, progress);
                } catch (IOException | DirectoryIteratorException | SecurityException ex) {
                    var cause = ex instanceof DirectoryIteratorException error ? error.getCause() : ex;
                    // A failed root listing cannot replace the scan currently on screen.
                    if (dir.equals(root)) {
                        if (cause instanceof IOException io) {
                            throw io;
                        }
                        throw new IOException("Cannot list the selected folder.", cause);
                    }
                    result.skip(root.relativize(dir), readFailure(cause, "Could not read folder"));
                }
            }
            progress.accept(new Progress(files, true));
        }

        private void list(Path dir, Consumer<Progress> progress) throws IOException {
            var path = root.relativize(dir);
            // Recheck queued directories and their mount before opening a stream.
            BasicFileAttributes attrs;
            if (reader.directoryWithoutLinks(dir)) {
                attrs = Files.readAttributes(dir, BasicFileAttributes.class, NOFOLLOW_LINKS);
            } else {
                checkDirectories(dir.getRoot(), dir.getParent(), reader, budget);
                attrs = reader.attributes(dir);
            }
            if (!attrs.isDirectory() || attrs.isSymbolicLink() || attrs.isOther()
                    || !reader.sameMount(store, dir)) {
                if (dir.equals(root)) {
                    throw new IOException("Unsupported folder or different volume");
                }
                result.skip(path, "Unsupported folder or different volume");
                return;
            }
            Object key = reader.directoryId(dir, attrs);
            if (key != null && !directories.add(key)) {
                result.skip(path, "Directory already visited");
                return;
            }
            try (var stream = Files.newDirectoryStream(dir)) {
                result.folder(path, attrs.lastModifiedTime().toInstant());
                // Compare sibling names with Windows Path semantics, without retaining their common prefix.
                var names = WindowsFiles.WINDOWS ? new HashSet<Path>() : null;
                for (var child : stream) {
                    budget.checkCancelled();
                    if (++visited > limit) {
                        result.skip(Scan.ROOT, "Entry limit reached. The scan stopped early.");
                        pending.clear();
                        break;
                    }
                    visit(child, names);
                    long now = System.nanoTime();
                    if (now - lastReport > 80_000_000L) {
                        progress.accept(new Progress(files, false));
                        lastReport = now;
                    }
                }
            }
        }

        private void visit(Path child, Set<Path> names) {
            var relative = root.relativize(child);
            if (names != null && !names.add(relative.getFileName())) {
                result.skip(relative, "Ambiguous path on a case-sensitive folder");
                return;
            }
            BasicFileAttributes entry;
            try {
                entry = reader.attributes(child);
            } catch (IOException | SecurityException ex) {
                String reason = WindowsFiles.WINDOWS
                        ? "Reparse point, offline file or unreadable metadata"
                        : "Could not read metadata";
                result.skip(relative, readFailure(ex, reason));
                return;
            }
            if (entry.isSymbolicLink()) {
                result.exclude(relative, Scan.Exclusion.SYMBOLIC_LINK);
            } else if (entry.isDirectory()) {
                if (relative.getNameCount() >= depth) {
                    result.skip(relative, "Depth limit reached");
                } else {
                    pending.push(child);
                    result.checkMemory();
                }
            } else if (entry.isRegularFile()) {
                var allocation = reader.read(child);
                if (allocation.status() == Allocation.Status.OTHER_MOUNT) {
                    result.skip(relative, "Different or unverified mount");
                } else {
                    result.file(relative, entry.lastModifiedTime().toInstant(), allocation);
                    files++;
                }
            } else if (entry.isOther()) {
                result.exclude(relative, Scan.Exclusion.SPECIAL_FILE);
            } else {
                result.skip(relative, "Unknown file type or size");
            }
        }
    }
}
