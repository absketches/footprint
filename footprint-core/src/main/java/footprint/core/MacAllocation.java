package footprint.core;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;

import static footprint.core.Allocation.UNKNOWN;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_LONG_UNALIGNED;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

/** One reusable, thread-confined Darwin getattrlist buffer per scan. No data fork is opened. */
final class MacAllocation implements Allocation.Reader {
    private static final int ATTR_CMN_RETURNED_ATTRS = 0x80000000; // Bitmap of attributes actually returned
    private static final int ATTR_CMN_OBJTYPE = 8; // File or directory type
    private static final int ATTR_CMN_FILEID = 0x02000000; // Identity shared by hard links
    private static final int COMMON = ATTR_CMN_OBJTYPE | ATTR_CMN_FILEID; // Required common attributes

    private static final int ATTR_FILE_LINKCOUNT = 1; // Number of hard links
    private static final int ATTR_FILE_ALLOCSIZE = 4; // Bytes allocated on disk
    private static final int FILE_ATTRS = ATTR_FILE_LINKCOUNT | ATTR_FILE_ALLOCSIZE; // Required file attributes

    private static final int FSOPT_NOFOLLOW = 1; // Inspect the final link itself
    private static final int FSOPT_NOFOLLOW_ANY = 0x800; // Reject links anywhere in the path

    private static final int VREG = 1; // Regular file
    private static final int VDIR = 2; // Directory

    private static final boolean CHECKS_ALL_COMPONENTS = supportsNoFollowAny(); // Kernel checks the whole path

    private final Arena arena = Arena.ofConfined(); // Owns this scan's native buffers
    private final MemorySegment request = arena.allocate(24, 4); // File attributes to request
    private final MemorySegment directory = arena.allocate(24, 4); // Type-only directory check
    private final MemorySegment path = arena.allocate(4096); // Null-terminated path

    // Darwin packs attributes in bit order at 4-byte alignment after the length and attribute_set_t.
    private final MemorySegment result = arena.allocate(48, 4); // Reused for both queries
    private final MethodHandle getattrlist; // Darwin metadata lookup

    static MacAllocation open() {
        var linker = Linker.nativeLinker();
        var symbol = linker.defaultLookup().find("getattrlist").orElseThrow();
        return new MacAllocation(linker.downcallHandle(symbol,
                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, JAVA_INT)));
    }

    private MacAllocation(MethodHandle getattrlist) {
        this.getattrlist = getattrlist;
        request.set(JAVA_SHORT, 0, (short) 5); // ATTR_BIT_MAP_COUNT
        request.set(JAVA_INT, 4, ATTR_CMN_RETURNED_ATTRS | COMMON);
        request.set(JAVA_INT, 16, FILE_ATTRS);
        directory.set(JAVA_SHORT, 0, (short) 5);
        directory.set(JAVA_INT, 4, ATTR_CMN_OBJTYPE);
    }

    private static boolean supportsNoFollowAny() {
        // Older kernels can ignore unknown flags. Keep the per-component check there.
        try {
            return Integer.parseInt(System.getProperty("os.version").split("\\.", 2)[0]) >= 14;
        } catch (NumberFormatException unavailable) {
            return false;
        }
    }

    private boolean query(Path target, MemorySegment attrs) {
        if (!ItemPaths.representable(target)) {
            return false;
        }
        try {
            path.setString(0, target.toString());
            int rc = (int) getattrlist.invokeExact(path, attrs, result, result.byteSize(),
                    FSOPT_NOFOLLOW | FSOPT_NOFOLLOW_ANY);
            return rc == 0;
        } catch (Throwable ex) {
            if (ex instanceof Error error) {
                throw error;
            }
            return false;
        }
    }

    // One kernel path lookup checks every ancestor. A failure falls back to the portable walk.
    @Override
    public boolean directoryWithoutLinks(Path target) {
        return CHECKS_ALL_COMPONENTS && query(target, directory)
                && result.get(JAVA_INT, 0) == 8 && result.get(JAVA_INT, 4) == VDIR;
    }

    @Override
    public Allocation read(Path file) {
        if (!query(file, request) || result.get(JAVA_INT, 0) != result.byteSize()
                || (result.get(JAVA_INT, 4) & COMMON) != COMMON
                || (result.get(JAVA_INT, 16) & FILE_ATTRS) != FILE_ATTRS) {
            return UNKNOWN;
        }
        if (result.get(JAVA_INT, 24) != VREG) {
            return UNKNOWN;
        }
        long id = result.get(JAVA_LONG_UNALIGNED, 28);
        int links = result.get(JAVA_INT, 36);
        long allocated = result.get(JAVA_LONG_UNALIGNED, 40);
        return Allocation.measured(allocated, links, links > 1 && id != 0 ? id : null);
    }

    @Override
    public void close() {
        arena.close();
    }
}
