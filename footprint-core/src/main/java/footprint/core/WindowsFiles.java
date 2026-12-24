package footprint.core;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Thread-confined scratch space for one traversal or file manager request. */
final class WindowsFiles implements Allocation.Reader {
    private final Arena arena = Arena.ofConfined(); // Owns the native buffers for this reader
    private final MemorySegment name = arena.allocate(32_768L * Character.BYTES, Character.BYTES); // UTF-16 path
    private final MemorySegment volume = arena.allocate(name.byteSize(), Character.BYTES); // Mount point in UTF-16
    private String rootMount; // Uniformly prefixed mount, when Windows can resolve it
    private final MemorySegment findData = arena.allocate(592, 4); // WIN32_FIND_DATAW
    private final MemorySegment basic = arena.allocate(40, 8); // FILE_BASIC_INFO
    private final MemorySegment standard = arena.allocate(24, 8); // FILE_STANDARD_INFO
    private final MemorySegment compression = arena.allocate(16, 8); // FILE_COMPRESSION_INFO
    private final MemorySegment info = arena.allocate(24, 8); // FILE_ID_INFO

    // Both supported Windows ABIs use 64-bit pointers.
    private final MemorySegment unicodeName = arena.allocate(16, 8); // UNICODE_STRING pointing to name
    private final MemorySegment objectAttributes = arena.allocate(48, 8); // NtOpenFile path and flags
    private final MemorySegment ioStatus = arena.allocate(16, 8); // IO_STATUS_BLOCK
    private final MemorySegment directory = arena.allocate(ADDRESS); // Returned directory handle

    static final boolean WINDOWS = FileSystems.getDefault().getSeparator().equals("\\"); // Native Windows paths
    private static final int DIRECTORY = 0x10; // Directory attribute
    private static final int REPARSE_POINT = 0x400; // Possible link, junction or mount point
    private static final int SYMLINK = 0xA000000C; // IO_REPARSE_TAG_SYMLINK
    private static final int OFFLINE = 0x1000; // Data unavailable locally
    private static final int RECALL_ON_OPEN = 0x40000; // Opening may fetch remote data
    private static final int RECALL_ON_DATA_ACCESS = 0x400000; // Reading may fetch remote data

    private static final int DRIVE_REMOVABLE = 2; // Removable local media
    private static final int DRIVE_FIXED = 3; // Fixed local drive
    private static final int READ_ATTRIBUTES = 0x80; // Request metadata access only
    private static final int SHARE_READ_WRITE_DELETE = 7; // Allow other processes to use the file

    private static final int BASIC_INFO = 0; // File attribute flags
    private static final int STANDARD_INFO = 1; // Allocation, link count and deletion status
    private static final int COMPRESSION_INFO = 8; // Storage used by compressed or sparse files
    private static final int ID_INFO = 18; // Volume serial number and file ID
    private static final int SPARSE = 0x200; // File may contain unallocated ranges
    private static final int COMPRESSED = 0x800; // Filesystem compression is enabled

    @Override
    public void close() {
        arena.close();
    }

    WindowsFiles() {
        final int caseInsensitive = 0x40; // Match ordinary Windows path lookup
        final int dontReparse = 0x1000; // Stop at the first reparse point

        unicodeName.set(ADDRESS, 8, name);
        objectAttributes.set(JAVA_INT, 0, (int) objectAttributes.byteSize());
        objectAttributes.set(ADDRESS, 16, unicodeName);
        objectAttributes.set(JAVA_INT, 24, caseInsensitive | dontReparse);
    }

    // Keep native linkage lazy. Other platforms never try to load a Windows DLL.
    private static final class Kernel {
        static final SymbolLookup LIB = SymbolLookup.libraryLookup("kernel32", Arena.global()); // Win32 entry points
        static final MethodHandle DRIVE = function("GetDriveTypeW", JAVA_INT, ADDRESS); // Check for local storage
        static final MethodHandle VOLUME_PATH = function("GetVolumePathNameW", JAVA_INT,
                ADDRESS, ADDRESS, JAVA_INT); // Mount point containing an entry
        static final MethodHandle FIND = function("FindFirstFileW", ADDRESS, ADDRESS, ADDRESS); // One directory entry
        static final MethodHandle FIND_CLOSE = function("FindClose", JAVA_INT, ADDRESS); // Release a search handle
        static final MethodHandle OPEN = function("CreateFileW", ADDRESS, ADDRESS, JAVA_INT, JAVA_INT,
                ADDRESS, JAVA_INT, JAVA_INT, ADDRESS); // Open a metadata handle
        static final MethodHandle INFO = function("GetFileInformationByHandleEx", JAVA_INT,
                ADDRESS, JAVA_INT, ADDRESS, JAVA_INT); // Read a specific information class
        static final MethodHandle CLOSE = function("CloseHandle", JAVA_INT, ADDRESS); // Release a native handle
        static final MethodHandle OPEN_DIRECTORY = directoryLookup(); // Optional NtOpenFile binding

        private static MethodHandle directoryLookup() {
            try {
                var nt = SymbolLookup.libraryLookup("ntdll", Arena.global());
                return Linker.nativeLinker().downcallHandle(nt.find("NtOpenFile").orElseThrow(),
                        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT));
            } catch (RuntimeException | LinkageError unavailable) {
                return null;
            }
        }

        private static MethodHandle function(String name, MemoryLayout result, MemoryLayout... args) {
            return Linker.nativeLinker().downcallHandle(LIB.find(name).orElseThrow(),
                    FunctionDescriptor.of(result, args));
        }
    }

    static boolean local(int drive) {
        return drive == DRIVE_FIXED || drive == DRIVE_REMOVABLE;
    }

    // On a handle, bit 0x40000 means extended attributes.
    static boolean readableHandle(int flags) {
        return (flags & (OFFLINE | RECALL_ON_DATA_ACCESS | REPARSE_POINT)) == 0;
    }

    void requireLocalDrive(Path path) throws IOException {
        var root = path.getRoot().toString();
        if (root.length() != 3 || root.charAt(1) != ':') {
            throw new IOException("Network paths are unsupported.");
        }
        try {
            name.setString(0, root, StandardCharsets.UTF_16LE);
            if (local((int) Kernel.DRIVE.invokeExact(name))) {
                return;
            }
        } catch (Throwable ex) {
            throw nativeFailure(ex);
        }
        throw new IOException("Choose a local drive.");
    }

    private MemorySegment widePath(Path path) {
        name.setString(0, "\\\\?\\" + path, StandardCharsets.UTF_16LE);
        return name;
    }

    // Windows preserves the long-path prefix in the returned mount point.
    // Use the same prefix at every depth, including for the selected folder.
    private String mountPoint(Path path) throws IOException {
        int capacity = (int) (volume.byteSize() / Character.BYTES);
        try {
            if ((int) Kernel.VOLUME_PATH.invokeExact(widePath(path), volume, capacity) == 0) {
                return null;
            }
            return volume.getString(0, StandardCharsets.UTF_16LE);
        } catch (Throwable ex) {
            throw nativeFailure(ex);
        }
    }

    void selectVolume(Path root, FileStore store) throws IOException {
        rootMount = mountPoint(root);
        if (!sameMount(store, root.getParent())) {
            throw new IOException("Choose a folder inside a local volume.");
        }
    }

    @Override
    public boolean sameMount(FileStore store, Path path) throws IOException {
        // OpenJDK retries failed SUBST lookups using the physical path of the handle.
        // Only compare native mount names when the JDK's path spellings differ.
        if (Allocation.Reader.super.sameMount(store, path)) {
            return true;
        }
        return rootMount != null && rootMount.equalsIgnoreCase(mountPoint(path));
    }

    static int checkedFlags(MemorySegment entry) throws IOException {
        int flags = entry.get(JAVA_INT, 0);
        if ((flags & (OFFLINE | RECALL_ON_OPEN | RECALL_ON_DATA_ACCESS)) != 0) {
            throw new IOException("Unavailable or offline entry.");
        }
        // dwReserved0 is a reparse tag only for reparse points.
        if ((flags & REPARSE_POINT) != 0 && entry.get(JAVA_INT, 36) != SYMLINK) {
            throw new IOException("Unsupported reparse point.");
        }
        return flags;
    }

    // RECALL_ON_OPEN is only reported by directory enumeration. Look up the
    // exact name in the parent before opening the entry, even for metadata.
    private int readFlags(Path path) throws IOException {
        String text = path.toString();
        if (text.indexOf('*') >= 0 || text.indexOf('?') >= 0) {
            throw new IOException("Cannot enumerate a wildcard path.");
        }
        try {
            var search = (MemorySegment) Kernel.FIND.invokeExact(widePath(path), findData);
            if (search.address() == -1L) {
                throw new IOException("Cannot enumerate entry.");
            }
            try {
                return checkedFlags(findData);
            } finally {
                int ignored = (int) Kernel.FIND_CLOSE.invokeExact(search);
            }
        } catch (IOException ex) {
            throw ex;
        } catch (Throwable ex) {
            throw nativeFailure(ex);
        }
    }

    void checkDirectory(Path path) throws IOException {
        if ((readFlags(path) & (REPARSE_POINT | DIRECTORY)) != DIRECTORY) {
            throw new IOException("Choose a directory without links.");
        }
    }

    // Ancestors were checked on discovery. Recheck the queued directory before
    // the metadata open, then use OBJ_DONT_REPARSE on the whole path.
    @Override
    public boolean directoryWithoutLinks(Path path) {
        if (Kernel.OPEN_DIRECTORY == null) {
            return false;
        }
        try {
            checkDirectory(path);
        } catch (IOException ex) {
            return false;
        }
        // FILE_OPEN_NO_RECALL cannot be combined with FILE_DIRECTORY_FILE.
        // Check the directory flag on the returned metadata handle instead.
        final int noRecall = 0x400000; // Avoid fetching offline content
        String nativePath = "\\??\\" + path;
        int length = nativePath.length() * Character.BYTES;
        if (length + Character.BYTES >= name.byteSize()) {
            return false;
        }
        name.setString(0, nativePath, StandardCharsets.UTF_16LE);
        unicodeName.set(JAVA_SHORT, 0, (short) length);
        unicodeName.set(JAVA_SHORT, 2, (short) (length + Character.BYTES));
        try {
            int status = (int) Kernel.OPEN_DIRECTORY.invokeExact(directory, READ_ATTRIBUTES, objectAttributes,
                    ioStatus, SHARE_READ_WRITE_DELETE, noRecall);
            if (status != 0) {
                return false;
            }
            var handle = directory.get(ADDRESS, 0);
            try {
                if (!query(handle, BASIC_INFO, basic)) {
                    return false;
                }
                int flags = basic.get(JAVA_INT, 32);
                return readableHandle(flags) && (flags & DIRECTORY) != 0;
            } finally {
                int ignored = (int) Kernel.CLOSE.invokeExact(handle);
            }
        } catch (Throwable ex) {
            if (ex instanceof Error fatal) {
                throw fatal;
            }
            return false;
        }
    }

    @Override
    public BasicFileAttributes attributes(Path path) throws IOException {
        int flags = readFlags(path);
        // Only confirmed symbolic links are expected exclusions. Junctions, mount
        // points and unknown reparse tags leave gaps in the scan.
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attrs.isSymbolicLink() && ((flags & REPARSE_POINT) != 0 || attrs.isOther())) {
            throw new IOException("Unsupported reparse point or device.");
        }
        return attrs;
    }

    private static IOException nativeFailure(Throwable t) {
        if (t instanceof VirtualMachineError fatal) {
            throw fatal;
        }
        return new IOException("Windows metadata checks unavailable.", t);
    }

    // BasicFileAttributes.fileKey() on Windows is null in OpenJDK 25.
    // FILE_ID_INFO consists of an 8-byte volume serial followed by a 16-byte file ID.
    record FileId(long volume, long low, long high) {}

    // The scanner has already checked the directory entry before requesting its ID or allocation.
    private MemorySegment openMetadata(Path path) throws Throwable {
        final int openExisting = 3; // Never create a missing path
        final int backupSemantics = 0x02000000; // Permit directory handles
        final int openReparsePoint = 0x00200000; // Open the entry itself
        final int noRecall = 0x00100000; // FILE_FLAG_OPEN_NO_RECALL

        // Never request FILE_READ_DATA. Keep all queries on the same no-follow handle.
        return (MemorySegment) Kernel.OPEN.invokeExact(widePath(path), READ_ATTRIBUTES, SHARE_READ_WRITE_DELETE,
                MemorySegment.NULL, openExisting, backupSemantics | openReparsePoint | noRecall, MemorySegment.NULL);
    }

    private static boolean query(MemorySegment handle, int kind, MemorySegment buffer) throws Throwable {
        return (int) Kernel.INFO.invokeExact(handle, kind, buffer, (int) buffer.byteSize()) != 0;
    }

    private FileId fileId(MemorySegment handle) throws Throwable {
        if (!query(handle, ID_INFO, info)) {
            return null;
        }
        long low = info.get(JAVA_LONG, 8);
        long high = info.get(JAVA_LONG, 16);
        if (low == 0 && high == 0) {
            return null;
        }
        return new FileId(info.get(JAVA_LONG, 0), low, high);
    }

    @Override
    public Object directoryId(Path root, BasicFileAttributes attrs) throws IOException {
        try {
            var handle = openMetadata(root);
            if (handle.address() == -1L) {
                return null;
            }
            try {
                return fileId(handle);
            } finally {
                int ignored = (int) Kernel.CLOSE.invokeExact(handle);
            }
        } catch (Throwable ex) {
            throw nativeFailure(ex);
        }
    }

    @Override
    public Allocation read(Path file) {
        try {
            var handle = openMetadata(file);
            if (handle.address() == -1L) {
                return Allocation.UNKNOWN;
            }
            try {
                if (!query(handle, BASIC_INFO, basic) || !query(handle, STANDARD_INFO, standard)) {
                    return Allocation.UNKNOWN;
                }
                int flags = basic.get(JAVA_INT, 32);
                if (!readableHandle(flags) || standard.get(JAVA_BYTE, 20) != 0 || standard.get(JAVA_BYTE, 21) != 0) {
                    return Allocation.UNKNOWN;
                }
                int links = standard.get(JAVA_INT, 16);
                long bytes = standard.get(JAVA_LONG, 0);
                if ((flags & (SPARSE | COMPRESSED)) != 0) {
                    // AllocationSize can include sparse holes. Ask for the stored stream size.
                    if (!query(handle, COMPRESSION_INFO, compression)) {
                        return Allocation.UNKNOWN;
                    }
                    bytes = compression.get(JAVA_LONG, 0);
                }
                return Allocation.measured(bytes, links, links > 1 ? fileId(handle) : null);
            } finally {
                int ignored = (int) Kernel.CLOSE.invokeExact(handle);
            }
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError fatal) {
                throw fatal;
            }
            return Allocation.UNKNOWN;
        }
    }
}
