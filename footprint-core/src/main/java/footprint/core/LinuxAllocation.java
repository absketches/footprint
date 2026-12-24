package footprint.core;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.nio.charset.Charset;
import java.nio.file.FileStore;
import java.nio.file.Path;
import java.util.Set;

import static footprint.core.Allocation.OTHER_MOUNT;
import static footprint.core.Allocation.UNKNOWN;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

/** Linux statx has a fixed layout across architectures, unlike struct stat. */
final class LinuxAllocation implements Allocation.Reader {
    private static final int AT_FDCWD = -100; // Resolve relative paths from the working directory
    private static final int AT_SYMLINK_NOFOLLOW = 0x100; // Inspect the final link itself
    private static final int AT_NO_AUTOMOUNT = 0x800; // Avoid triggering an automount

    private static final int TYPE = 1; // File type bits in stx_mode
    private static final int NLINK = 4; // Hard link count
    private static final int INO = 0x100; // Inode number for hard link detection
    private static final int BLOCKS = 0x400; // Allocated units of 512 bytes
    private static final int MOUNT = 0x1000; // Mount ID for boundary checks
    private static final int REQUIRED = TYPE | NLINK | BLOCKS; // Minimum fields for a size reading
    private static final long ATTR_MOUNT_ROOT = 0x2000; // Entry is the root of a mount

    // UnixPath uses the JVM's filename encoding, independently of file.encoding.
    private static final Charset PATH_ENCODING = Charset.forName(System.getProperty("sun.jnu.encoding",
            System.getProperty("native.encoding")));

    private final Arena arena; // Owns this scan's native buffers
    private final MemorySegment name; // Null-terminated path in the filesystem encoding
    private final MemorySegment stat; // Reusable statx result
    private final MethodHandle statx; // Optional kernel metadata lookup
    private final DirectoryLookup directories; // Optional openat2 path check

    private final FileStore store; // Fallback for missing device information
    private final long rootMount; // Selected folder's mount ID, or zero if unavailable
    private final long rootDevice; // Device major and minor numbers packed together
    private final Set<Path> mountPoints; // Mount table fallback when mount IDs are unavailable

    record FileId(int major, int minor, long inode) {}

    // openat2 can check the entire path in one metadata-only lookup on Linux 5.6+.
    // Keep this optional and independent of statx. The O_DIRECTORY flag varies by ABI.
    private record DirectoryLookup(MethodHandle syscall, MethodHandle close, MemorySegment how) {

        private static final long SYS_OPENAT2 = 437; // System call number on x64 and ARM64
        private static final long O_PATH = 1 << 21; // Obtain a metadata-only descriptor
        private static final long O_CLOEXEC = 1 << 19; // Close the descriptor on exec
        private static final long RESOLVE_NO_SYMLINKS = 0x04; // Reject links in every path component

        static DirectoryLookup open(Arena arena) {
            int directoryFlag = switch (System.getProperty("os.arch")) {
                case "amd64", "x86_64" -> 1 << 16;
                case "aarch64", "arm64" -> 1 << 14;
                default -> 0;
            };
            if (directoryFlag == 0) {
                return null;
            }
            try {
                var linker = Linker.nativeLinker();
                var symbols = linker.defaultLookup();
                var syscall = linker.downcallHandle(symbols.find("syscall").orElseThrow(),
                        FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG),
                        Linker.Option.firstVariadicArg(1));
                var close = linker.downcallHandle(symbols.find("close").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, JAVA_INT));
                // struct open_how contains three u64 fields. Mode stays zero.
                var how = arena.allocate(24, 8);
                how.set(JAVA_LONG, 0, O_PATH | O_CLOEXEC | directoryFlag);
                how.set(JAVA_LONG, 16, RESOLVE_NO_SYMLINKS);
                return new DirectoryLookup(syscall, close, how);
            } catch (LinkageError | RuntimeException unavailable) {
                return null;
            }
        }

        boolean check(MemorySegment name) throws Throwable {
            long fd = (long) syscall.invokeExact(SYS_OPENAT2, AT_FDCWD, name, how, how.byteSize());
            if (fd < 0) {
                return false;
            }
            return (int) close.invokeExact((int) fd) == 0;
        }
    }

    private boolean writePath(Path path) {
        if (!ItemPaths.representable(path)) {
            return false;
        }
        var bytes = path.toString().getBytes(PATH_ENCODING);
        if (bytes.length >= name.byteSize()) {
            return false;
        }
        MemorySegment.copy(bytes, 0, name, JAVA_BYTE, 0, bytes.length);
        name.set(JAVA_BYTE, bytes.length, (byte) 0);
        return true;
    }

    @Override
    public boolean directoryWithoutLinks(Path directory) {
        if (directories == null || !writePath(directory)) {
            return false;
        }
        try {
            return directories.check(name);
        } catch (Throwable ex) {
            if (ex instanceof Error error) {
                throw error;
            }
            return false;
        }
    }

    static LinuxAllocation open(Path root, FileStore store) throws IOException {
        var arena = Arena.ofConfined();
        try {
            return new LinuxAllocation(arena, root, store);
        } catch (IOException | RuntimeException | Error failure) {
            arena.close();
            throw failure;
        }
    }

    private static MethodHandle statxHandle() {
        try {
            var linker = Linker.nativeLinker();
            var symbol = linker.defaultLookup().find("statx").orElseThrow();
            return linker.downcallHandle(symbol,
                    FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS));
        } catch (LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    private LinuxAllocation(Arena arena, Path root, FileStore store) throws IOException {
        this.arena = arena;
        name = arena.allocate(4096);
        stat = arena.allocate(256, 8);
        statx = statxHandle();
        directories = DirectoryLookup.open(arena);
        this.store = store;
        int mask = query(root, TYPE | MOUNT);
        rootMount = mountId(mask);
        rootDevice = device(mask);
        mountPoints = rootMount == 0 ? LinuxMounts.under(root, PATH_ENCODING) : Set.of();
        if (mountRoot(mask) || mountPoints.contains(root)
                || rootMount != 0 && rootMount != mountId(query(root.getParent(), MOUNT))) {
            throw new IOException("Choose a folder inside a local volume.");
        }
    }

    @Override
    public boolean sameMountForReveal(FileStore rootStore, Path path) {
        return !LinuxMounts.crosses(mountPoints, path.getParent()) && sameMount(rootStore, path);
    }

    @Override
    public boolean sameMount(FileStore rootStore, Path path) {
        // The walk only queues children of directories that passed this check.
        if (mountPoints.contains(path)) {
            return false;
        }
        int mask = query(path, TYPE | MOUNT);
        if (mask == 0) {
            return rootMount == 0 && ItemPaths.representable(path) && Allocation.sameStore(store, path);
        }
        return local(path, mask);
    }

    // The device major and minor are adjacent 32-bit fields. Only equality matters here.
    private long device(int mask) {
        return (mask & TYPE) == 0 ? 0 : stat.get(JAVA_LONG, 136);
    }

    private boolean local(Path path, int mask) {
        if (mountRoot(mask)) {
            return false;
        }
        if (rootMount != 0) {
            return rootMount == mountId(mask);
        }
        long device = device(mask);
        if (rootDevice != 0 && device != 0) {
            return device == rootDevice;
        }
        return Allocation.sameStore(store, path);
    }

    private boolean mountRoot(int mask) {
        // stx_attributes is meaningful only for bits present in stx_attributes_mask.
        return mask != 0 && (stat.get(JAVA_LONG, 8) & stat.get(JAVA_LONG, 56) & ATTR_MOUNT_ROOT) != 0;
    }

    private int query(Path path, int mask) {
        if (statx == null || !writePath(path)) {
            return 0;
        }
        try {
            int rc = (int) statx.invokeExact(AT_FDCWD, name, AT_SYMLINK_NOFOLLOW | AT_NO_AUTOMOUNT,
                    mask, stat);
            return rc == 0 ? stat.get(JAVA_INT, 0) : 0;
        } catch (Throwable ex) {
            if (ex instanceof Error error) {
                throw error;
            }
            return 0;
        }
    }

    private long mountId(int mask) {
        // Some emulators set the mask but return zero for every mount.
        return (mask & MOUNT) == 0 ? 0 : stat.get(JAVA_LONG, 144);
    }

    @Override
    public Allocation read(Path file) {
        // The traversal has checked the containing directory. Only a file bind can intervene.
        if (mountPoints.contains(file)) {
            return OTHER_MOUNT;
        }
        int mask = query(file, REQUIRED | INO | MOUNT);
        // A failed metadata lookup alone cannot establish a mount boundary.
        if (mask == 0) {
            return UNKNOWN;
        }
        if (!local(file, mask)) {
            return OTHER_MOUNT;
        }
        if ((mask & REQUIRED) != REQUIRED) {
            return UNKNOWN;
        }
        if ((stat.get(JAVA_SHORT, 28) & 0170000) != 0100000) {
            return UNKNOWN;
        }
        int links = stat.get(JAVA_INT, 16);
        long inode = stat.get(JAVA_LONG, 32);
        var id = links > 1 && (mask & INO) != 0 && inode != 0
                ? new FileId(stat.get(JAVA_INT, 136), stat.get(JAVA_INT, 140), inode)
                : null;
        long blocks = stat.get(JAVA_LONG, 48);
        if (blocks < 0 || blocks > Long.MAX_VALUE / 512) {
            return UNKNOWN;
        }
        return Allocation.measured(blocks * 512, links, id);
    }

    @Override
    public void close() {
        arena.close();
    }
}
