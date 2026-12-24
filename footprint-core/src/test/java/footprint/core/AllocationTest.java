package footprint.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

class AllocationTest {
    private static final Instant DATE = Instant.EPOCH; // Fixed modification time
    private static final Path ROOT = Path.of("generated"); // Synthetic scan root

    @Test
    void linuxMountFallbackRecognizesSameDeviceBindsAndEscapedNames() throws IOException {
        var root = Path.of("/work");
        var table = """
                1 0 8:1 / / rw - ext4 /dev/sample rw
                2 1 8:1 /source /work/project\\040files rw - ext4 /dev/sample rw
                3 1 8:1 /original /work/copy.txt rw - ext4 /dev/sample rw
                4 1 8:1 /other /workspace rw - ext4 /dev/sample rw
                """;
        var mounts = LinuxMounts.read(root, new BufferedReader(new StringReader(table)));
        assertEquals(2, mounts.size());
        assertTrue(LinuxMounts.crosses(mounts, root.resolve("copy.txt")));
        assertTrue(LinuxMounts.crosses(mounts, root.resolve("project files/nested")));
        assertFalse(LinuxMounts.crosses(mounts, root.resolve("project files-old")));
    }

    @Test
    void distinguishesVirtualDisksFromPhotographs() {
        assertEquals(Category.DISK_IMAGES, Category.of("Docker.raw"));
        assertEquals(Category.DISK_IMAGES, Category.of("DOCKER.RAW"));
        assertEquals(Category.DISK_IMAGES, Category.of("machine.qcow2"));
        assertEquals(Category.IMAGES, Category.of("portrait.raw"));
    }

    @Test
    void allocationAgreesAcrossFolderAndTypeTotals() {
        var b = new Scan.Builder(ROOT);
        b.folder(Scan.ROOT, DATE);
        b.folder(Path.of("Library"), DATE);
        b.folder(Path.of("Library", "VM"), DATE);
        b.file(Path.of("Library", "VM", "Docker.raw"), DATE, 116_296_101_888L);
        b.folder(Path.of("Desktop"), DATE);
        b.file(Path.of("Desktop", "movie.mov"), DATE, 124_100_001_792L);
        b.file(Path.of("photo.raw"), DATE, 4096);
        var scan = b.build(DATE, null);
        assertEquals(scan.total(), b.build(DATE, null).total(), "Building twice must not recount children");
        assertEquals(240_396_107_776L, scan.total().allocatedBytes());
        assertEquals(0, scan.total().unmeasured());
        assertEquals("Desktop", scan.children(Scan.ROOT).getFirst().name());
        assertEquals(116_296_101_888L, scan.get(Path.of("Library")).allocatedBytes());
        assertEquals(116_296_101_888L, scan.totals().get(Category.DISK_IMAGES));
        assertEquals(4096, scan.totals().get(Category.IMAGES));
        assertEquals(scan.total().allocatedBytes(),
                scan.totals().values().stream().mapToLong(Long::longValue).sum());
    }

    @Test
    void unmeasuredFilesRemainDistinctFromMeasuredZeroes() {
        var b = new Scan.Builder(ROOT);
        b.folder(Scan.ROOT, DATE);
        b.file(Path.of("missing.jpg"), DATE, Allocation.UNKNOWN);
        var unavailable = b.build(DATE, null);
        assertTrue(unavailable.partial(Scan.ROOT));
        assertEquals(1, unavailable.total().unmeasured());
        assertTrue(unavailable.children(Scan.ROOT).isEmpty());
        assertTrue(unavailable.totals().isEmpty());

        b.file(Path.of("known.jpg"), DATE, 4096);
        b.file(Path.of("empty.img"), DATE, 0);
        b.file(Path.of("reserved.img"), DATE, 8192);
        var scan = b.build(DATE, null);
        assertEquals(0, scan.get(Path.of("empty.img")).unmeasured());
        assertEquals(1, scan.unmeasured(Category.IMAGES));
        assertEquals(List.of(Path.of("missing.jpg")), scan.unmeasuredExamples());
        assertEquals(2, scan.total().files());
        assertEquals(12_288, scan.total().allocatedBytes());
        assertEquals(Map.of(Category.IMAGES, 4096L, Category.DISK_IMAGES, 8192L), scan.totals());
        assertEquals(List.of("reserved.img", "known.jpg"),
                scan.children(Scan.ROOT).stream().map(Entry::name).toList());
    }

    @Test
    void hiddenPathsDoNotInflateFolderSizesOrCounts() {
        var b = new Scan.Builder(ROOT);
        b.folder(Scan.ROOT, DATE);
        var mixed = Path.of("mixed");
        var hidden = Path.of("other");
        b.folder(mixed, DATE);
        b.folder(hidden, DATE);
        var linked = Allocation.measured(4096, 2, 1);
        b.file(hidden.resolve("second.zip"), DATE, linked);
        b.file(mixed.resolve("owner.txt"), DATE, linked);
        b.file(mixed.resolve("unknown.mov"), DATE, Allocation.UNKNOWN);
        b.file(mixed.resolve("empty.txt"), DATE, 0);
        b.file(hidden.resolve("unknown.jpg"), DATE, Allocation.UNKNOWN);
        b.file(Path.of("larger.txt"), DATE, 8192);
        var scan = b.build(DATE, null);
        assertEquals(2, scan.total().files());
        assertEquals(12_288, scan.total().allocatedBytes());
        assertEquals(Map.of(Category.DOCUMENTS, 12_288L), scan.totals());
        assertEquals(Category.ARCHIVES, scan.get(hidden.resolve("second.zip")).category());
        assertEquals(Category.DOCUMENTS, scan.get(mixed.resolve("empty.txt")).category());
        assertTrue(scan.partial(mixed));
        assertEquals(List.of(scan.get(mixed)), scan.folders(Scan.ROOT));
        assertEquals(List.of("larger.txt", "mixed"), scan.children(Scan.ROOT).stream().map(Entry::name).toList());
        assertEquals(1, scan.children(mixed).size());
        assertTrue(scan.children(hidden).isEmpty());
    }

    @Test
    @EnabledOnOs({OS.WINDOWS, OS.LINUX, OS.MAC})
    void sparseGrowthChangesAllocationButPreservesLength(@TempDir Path temp) throws Throwable {
        var root = temp.toRealPath();
        var store = Files.getFileStore(root).type();
        boolean windows = WindowsFiles.WINDOWS;
        if (windows) {
            assumeTrue(store.equalsIgnoreCase("NTFS"), "Windows fixture requires NTFS");
        }
        if (System.getProperty("os.name").startsWith("Mac")) {
            assumeTrue(store.equals("apfs"));
        }
        var file = root.resolve("Docker.raw");
        long length = windows ? 16L * 1024 * 1024 : 9_000_000_000L;
        try (var channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                StandardOpenOption.SPARSE)) {
            channel.write(ByteBuffer.wrap(new byte[] {1}), length - 1);
            // NTFS can defer sparse allocation until buffered writes reach disk.
            channel.force(true);
        }
        var scanner = new MetadataScanner();
        long before = checkedAllocation(scanner, file, length);
        assertTrue(before > 0 && before < 1_000_000, "Initial sparse allocation was " + before + " bytes");
        var modified = Files.getLastModifiedTime(file);
        byte[] data = new byte[1024 * 1024];
        new java.util.Random(1).nextBytes(data);
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
            var buffer = ByteBuffer.wrap(data);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
        Files.setLastModifiedTime(file, modified);
        long after = checkedAllocation(scanner, file, length);
        assertTrue(after > before, "Expected allocation to grow from " + before + " bytes, got " + after);
        try (var source = MetadataScanner.ScanRoot.open(root, ScanBudget.DEFAULT)) {
            var reader = source.reader();
            assertEquals(Allocation.UNKNOWN, reader.read(root.resolve("gone")));
            if (!windows) {
                var link = Files.createSymbolicLink(root.resolve("alias"), file);
                assertNotEquals(Allocation.Status.MEASURED, reader.read(link).status());
            }
        }
    }

    private static long checkedAllocation(MetadataScanner scanner, Path file, long length) throws Throwable {
        var scan = scanner.scan(file.getParent(), p -> {
        });
        assertEquals(0, scan.total().unmeasured());
        assertEquals(length, Files.size(file));
        long bytes = allocatedBytes(file);
        assertEquals(bytes, scan.total().allocatedBytes());
        return bytes;
    }

    private static long allocatedBytes(Path file) throws Throwable {
        if (WindowsFiles.WINDOWS) {
            // Independent of the scanner's GetFileInformationByHandleEx queries.
            try (var arena = Arena.ofConfined()) {
                var function = SymbolLookup.libraryLookup("kernel32", arena).find("GetCompressedFileSizeW")
                        .orElseThrow();
                var size = Linker.nativeLinker().downcallHandle(function,
                        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
                var path = arena.allocateFrom("\\\\?\\" + file, StandardCharsets.UTF_16LE);
                var high = arena.allocate(JAVA_INT);
                int low = (int) size.invokeExact(path, high);
                assertNotEquals(-1, low, "GetCompressedFileSizeW failed for the 16 MiB sparse fixture");
                return ((long) high.get(JAVA_INT, 0) << 32) | Integer.toUnsignedLong(low);
            }
        }
        String option = System.getProperty("os.name").equals("Linux") ? "-c" : "-f";
        var stat = new ProcessBuilder("/usr/bin/stat", option, "%b", file.toString()).start();
        String out = stat.inputReader().readLine();
        assertEquals(0, stat.waitFor());
        return Math.multiplyExact(Long.parseLong(out), 512);
    }
}
