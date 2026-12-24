package footprint.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ScanTest {
    @TempDir
    Path temp;
    private static final Instant DATE = Instant.parse("2025-08-01T10:00:00Z"); // Fixed scan time
    private static final Path ROOT = Path.of("Sample"); // Synthetic scan root

    private Path fixture() throws IOException {
        return Files.createDirectory(temp.toRealPath().resolve("sample"));
    }

    private Scan read(Path root) throws IOException {
        return new MetadataScanner().scan(root, p -> {
        });
    }

    @Test
    void countsEachPathOnceAndPreservesFiles() throws IOException {
        var root = fixture();
        var nested = Files.createDirectories(root.resolve("café 山/child"));
        var data = new byte[8192];
        new Random(1).nextBytes(data);
        var image = Files.write(nested.resolve("sample.JPG"), data);
        var modified = Files.getLastModifiedTime(image);
        Files.write(root.resolve("sample.JPG"), new byte[16384]);
        Files.createFile(root.resolve(".hidden"));
        Files.createDirectory(root.resolve("empty"));
        var result = read(root);
        assertEquals(0, result.missed());
        assertEquals(2, result.total().files());
        var photo = result.get(root.relativize(image));
        assertTrue(photo.allocatedBytes() > 0);
        assertEquals(photo.allocatedBytes(), result.get(root.relativize(nested)).allocatedBytes());
        assertEquals(photo.allocatedBytes() + result.get(Path.of("sample.JPG")).allocatedBytes(),
                result.total().allocatedBytes());
        assertEquals(Map.of(Category.IMAGES, result.total().allocatedBytes()), result.totals());
        assertEquals(0, result.get(Path.of("empty")).files());
        assertNotNull(result.get(Path.of(".hidden")));
        assertArrayEquals(data, Files.readAllBytes(image));
        assertEquals(modified, Files.getLastModifiedTime(image));
    }

    @Test
    void noObservationsInEmptyFolder() throws IOException {
        var result = read(fixture());
        assertEquals(0, result.total().allocatedBytes());
        assertEquals(0, result.total().files());
        assertTrue(result.children(Scan.ROOT).isEmpty());
    }

    @Test
    void excludesLinksAndRefusesLinkedRoots() throws IOException {
        var root = fixture();
        var inside = Files.createDirectory(root.resolve("inside"));
        Files.write(inside.resolve("photo"), new byte[9]);
        var outside = Files.move(inside, root.getParent().resolve("outside"));
        try {
            Files.createSymbolicLink(inside, outside);
        } catch (FileSystemException ex) {
            if (!WindowsFiles.WINDOWS) {
                throw ex;
            }
            assumeTrue(false, "Windows account cannot create symbolic links. Junction coverage runs separately.");
        }
        Files.createSymbolicLink(root.resolve("loop"), root);
        var linked = read(root);
        assertEquals(0, linked.missed());
        assertEquals(Map.of(Scan.Exclusion.SYMBOLIC_LINK, 2L), linked.exclusionCounts());
        assertEquals(0, linked.total().files());
        assertThrows(IOException.class, () -> read(inside));
        assertThrows(IOException.class, () -> read(inside.resolve("..")));
        assertThrows(IOException.class, () -> read(root.resolve("loop/sample")));
        try (var source = MetadataScanner.ScanRoot.open(root, ScanBudget.DEFAULT)) {
            Files.createDirectory(outside.resolve("nested"));
            assertFalse(source.reader().directoryWithoutLinks(inside));
            assertFalse(source.reader().directoryWithoutLinks(inside.resolve("nested")));
        }
    }

    @Test
    @EnabledOnOs({OS.MAC, OS.LINUX})
    void countsFrameworkBinaryOnceAndExcludesLinksAndSpecialFiles() throws Exception {
        var root = fixture();
        var framework = Files.createDirectories(root.resolve("Example.framework/Versions/A"));
        Files.write(framework.resolve("Example"), new byte[120]);
        Files.createSymbolicLink(root.resolve("Example.framework/Versions/Current"), Path.of("A"));
        Files.createSymbolicLink(root.resolve("Example.framework/Example"), Path.of("Versions/Current/Example"));
        Files.createSymbolicLink(root.resolve("dangling"), Path.of("nowhere"));
        assertEquals(0, new ProcessBuilder("mkfifo", "pipe").directory(root.toFile()).start().waitFor());
        var before = read(root);
        assertEquals(0, before.missed());
        assertTrue(before.gaps().isEmpty());
        assertEquals(4, before.excluded());
        assertEquals(Map.of(Scan.Exclusion.SYMBOLIC_LINK, 3L, Scan.Exclusion.SPECIAL_FILE, 1L),
                before.exclusionCounts());
        assertEquals(1, before.total().files());
        assertEquals(before.get(root.relativize(framework.resolve("Example"))).allocatedBytes(),
                before.total().allocatedBytes());
    }

    @Test
    void windowsLocalDrivesAndMetadataHandles() {
        for (int type : new int[] {0, 1, 4, 5, 6}) {
            assertFalse(WindowsFiles.local(type));
        }
        assertTrue(WindowsFiles.local(2));
        assertTrue(WindowsFiles.local(3));
        assertTrue(WindowsFiles.readableHandle(0x20));
        // The same bit means recall on enumeration and extended attributes on a handle.
        assertTrue(WindowsFiles.readableHandle(0x40000 | 0x20));
        for (int bit : new int[] {-1, 0x400, 0x1000, 0x400000}) {
            assertFalse(WindowsFiles.readableHandle(0x20 | bit));
        }
    }

    @Test
    void windowsEnumerationRejectsRecallFlagsAndUnknownReparseTags() throws IOException {
        // A WIN32_FIND_DATAW buffer lets every platform exercise enumeration-only flags.
        var entry = MemorySegment.ofArray(new int[592 / Integer.BYTES]);
        entry.set(JAVA_INT, 36, 0xA000000C);
        for (int type : new int[] {0x20, 0x10, 0x400, 0x410}) {
            entry.set(JAVA_INT, 0, type);
            assertEquals(type, WindowsFiles.checkedFlags(entry));
            for (int flag : new int[] {0x1000, 0x40000, 0x400000}) {
                entry.set(JAVA_INT, 0, type | flag);
                assertThrows(IOException.class, () -> WindowsFiles.checkedFlags(entry));
            }
        }
        entry.set(JAVA_INT, 0, 0x410);
        for (int tag : new int[] {0, 0xA0000003, 0x9000001A}) {
            entry.set(JAVA_INT, 36, tag);
            assertThrows(IOException.class, () -> WindowsFiles.checkedFlags(entry));
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void skipsOfflineEntriesAndRejectsOfflineAncestorsOnScanAndReveal() throws Exception {
        var root = fixture();
        var folder = Files.createDirectory(root.resolve("offline folder"));
        var nested = Files.createDirectory(folder.resolve("nested"));
        var file = Files.createFile(root.resolve("offline.txt"));
        var child = Files.createFile(nested.resolve("child.txt"));
        Files.createFile(root.resolve("available.txt"));
        var before = read(root);
        var fileEntry = before.get(file.getFileName());
        var childEntry = before.get(root.relativize(child));
        assertEquals(file, MetadataScanner.location(before, fileEntry));
        assertEquals(child, MetadataScanner.location(before, childEntry));
        try {
            setOffline(file, true);
            setOffline(folder, true);
            try (var windows = new WindowsFiles()) {
                assertFalse(windows.directoryWithoutLinks(folder));
            }
            var scan = read(root);
            assertEquals(2, scan.missed());
            assertNotNull(scan.get(Path.of("available.txt")));
            assertNull(scan.get(file.getFileName()));
            assertNull(scan.get(folder.getFileName()));
            assertThrows(IOException.class, () -> read(folder));
            assertThrows(IOException.class, () -> read(nested));
            assertThrows(IOException.class, () -> MetadataScanner.location(before, fileEntry));
            assertThrows(IOException.class, () -> MetadataScanner.location(before, childEntry));
        } finally {
            setOffline(folder, false);
            setOffline(file, false);
        }
    }

    private static void setOffline(Path path, boolean offline) throws Exception {
        var attrib = new ProcessBuilder("attrib.exe", offline ? "+o" : "-o", path.toString())
                .inheritIO().start();
        assertEquals(0, attrib.waitFor());
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void refusesJunctionsAtEveryLevel() throws Exception {
        var root = fixture();
        // Check the syntax guard directly so this test never contacts a network location.
        var network = Path.of("\\\\server\\share\\folder");
        try (var windows = new WindowsFiles()) {
            assertThrows(IOException.class, () -> windows.requireLocalDrive(network));
        }
        Path outside = Files.createDirectory(root.resolveSibling("outside"));
        Files.createDirectory(outside.resolve("nested"));
        Files.write(outside.resolve("private.dat"), new byte[100]);
        // Use constant arguments under the generated temp directory. No user paths go to cmd.
        var mklink = new ProcessBuilder("cmd.exe", "/d", "/c", "mklink", "/J",
                Path.of("sample", "junction").toString(), "outside")
                .directory(root.getParent().toFile()).inheritIO().start();
        assertEquals(0, mklink.waitFor());
        Path junction = root.resolve("junction");
        try {
            assertTrue(Files.isSameFile(junction, outside));
            try (var windows = new WindowsFiles()) {
                assertTrue(windows.directoryWithoutLinks(outside.resolve("nested")));
                assertFalse(windows.directoryWithoutLinks(junction));
                assertFalse(windows.directoryWithoutLinks(junction.resolve("nested")));
            }
            var scan = read(root);
            assertEquals(0, scan.total().files());
            assertEquals(1, scan.missed());
            assertThrows(IOException.class, () -> read(junction));
            assertThrows(IOException.class, () -> read(junction.resolve("nested")));
        } finally {
            Files.delete(junction);
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void longFolderCanBeSelectedDirectlyAndRevealedFromItsParent() throws IOException {
        var parent = fixture();
        // Only the child needs the JDK's extended path prefix.
        var folder = Files.createDirectory(parent.resolve("d".repeat(250)));
        Files.write(folder.resolve("file.txt"), new byte[8192]);

        var scan = read(parent);
        assertEquals(folder, MetadataScanner.location(scan, scan.get(folder.getFileName())));
        assertEquals(1, read(folder).total().files());
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    @EnabledIfEnvironmentVariable(named = "GITHUB_ACTIONS", matches = "true")
    void scansAndRevealsNestedFilesOnSubstDrive() throws Throwable {
        var root = fixture();
        var relative = Path.of("nested", "file.txt");
        Files.createDirectory(root.resolve(relative.getParent()));
        Files.write(root.resolve(relative), new byte[8192]);

        var drives = List.of(File.listRoots());
        char letter = 'Z';
        while (letter >= 'D' && drives.contains(new File(letter + ":\\"))) {
            letter--;
        }
        assertTrue(letter >= 'D', "No free drive letter");
        String drive = letter + ":";
        String target = root.getParent().toString();
        try (var arena = Arena.ofConfined()) {
            var define = Linker.nativeLinker().downcallHandle(
                    SymbolLookup.libraryLookup("kernel32", arena).find("DefineDosDeviceW").orElseThrow(),
                    FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS));
            var device = arena.allocateFrom(drive, StandardCharsets.UTF_16LE);
            var directory = arena.allocateFrom(target, StandardCharsets.UTF_16LE);
            assertEquals(0, new ProcessBuilder("subst.exe", drive, target).inheritIO().start().waitFor());
            try {
                var mapped = Path.of(drive + "\\").resolve(root.getFileName());
                assertTrue(Files.isSameFile(root, mapped));
                var scan = read(mapped);
                assertEquals(0, scan.missed());
                assertEquals(1, scan.total().files());
                assertEquals(mapped.resolve(relative), MetadataScanner.location(scan, scan.get(relative)));
            } finally {
                // DDD_REMOVE_DEFINITION | DDD_EXACT_MATCH_ON_REMOVE removes only this mapping.
                assertTrue((int) define.invokeExact(0x2 | 0x4, device, directory) != 0, "Cannot remove " + drive);
            }
        }
    }

    @Test
    void rechecksLocationBeforeReveal() throws IOException {
        var root = fixture();
        var file = Files.createFile(root.resolve("sample file.txt"));
        var result = read(root);
        var item = result.get(file.getFileName());
        assertEquals(file, MetadataScanner.location(result, item));
        Files.write(file, new byte[7]);
        assertEquals(file, MetadataScanner.location(result, item));
        Files.move(file, root.resolve("moved"));
        assertThrows(IOException.class, () -> MetadataScanner.location(result, item));
        Files.createDirectory(file);
        assertThrows(IOException.class, () -> MetadataScanner.location(result, item));
    }

    @Test
    void hardLinksHaveOneStableAllocationAcrossFolders() throws IOException {
        var root = fixture();
        var original = Files.write(Files.createDirectory(root.resolve("Z")).resolve("original.txt"),
                new byte[8192]);
        var first = read(root);
        var link = Files.createLink(Files.createDirectory(root.resolve("A")).resolve("link.jpg"), original);
        var full = read(root);
        assertEquals(1, full.total().files());
        assertEquals(0, full.total().unmeasured());
        assertTrue(first.total().allocatedBytes() > 0);
        assertEquals(first.total().allocatedBytes(), full.total().allocatedBytes());
        assertEquals(1, full.get(root.relativize(original)).sharedPaths());
        assertEquals(full.total().allocatedBytes(), full.get(root.relativize(link)).allocatedBytes());
        assertEquals(full.total().allocatedBytes(), full.totals().get(Category.IMAGES));
        assertEquals(full.children(Scan.ROOT), read(root).children(Scan.ROOT));
    }

    @Test
    void interruptedScanIsNeverPublished() throws IOException {
        var root = fixture();
        for (int i = 0; i < 64; i++) {
            Files.createFile(root.resolve("example-" + i));
        }
        var scanner = new MetadataScanner();
        assertThrows(CancellationException.class, () -> scanner.scan(root, () -> true, p -> fail()));
        // Let indexing start before cancelling. Polling only at phase boundaries would miss this.
        var polls = new AtomicInteger();
        assertThrows(CancellationException.class, () -> scanner.scan(root,
                () -> polls.get() > 0 && polls.decrementAndGet() == 0,
                progress -> {
                    if (progress.indexing()) {
                        polls.set(16);
                    }
                }));
        var limited = new MetadataScanner(1, 1).scan(root, p -> {
        });
        assertEquals(1, limited.missed());
        assertTrue(limited.partial(Scan.ROOT));
    }

    @Test
    void lateAccessFailuresRemainVisibleAfterManyLinks() {
        var b = new Scan.Builder(ROOT);
        b.folder(Scan.ROOT, DATE);
        var deep = Path.of("nested", "deep");
        b.folder(Path.of("nested"), DATE);
        b.folder(deep, DATE);
        b.folder(Path.of("sibling"), DATE);
        long beforeSkips = b.indexBytes();
        for (int i = 0; i < 120; i++) {
            b.exclude(Path.of("nested", "link-" + i), Scan.Exclusion.SYMBOLIC_LINK);
        }
        for (int i = 0; i < 60; i++) {
            b.skip(deep.resolve("folder-" + i), "Depth limit reached");
        }
        b.skip(deep, "Access denied");
        assertEquals(beforeSkips, b.indexBytes(), "Skipped and excluded paths have no index rows");
        for (int i = 0; i < 20; i++) {
            b.file(deep.resolve("missing-" + i), DATE, Allocation.UNKNOWN);
        }
        assertTrue(b.indexBytes() > beforeSkips, "Unmeasured files still occupy index rows");
        b.skip(Path.of("restricted"), "Access denied");
        var scan = b.build(DATE, null);
        assertEquals(120, scan.excluded());
        assertTrue(scan.hasExclusions(Path.of("nested")));
        assertFalse(scan.hasExclusions(Scan.ROOT));
        assertFalse(scan.hasExclusions(deep));
        assertEquals(62, scan.missed());
        assertEquals(50, scan.gaps().size());
        assertTrue(scan.gaps().contains(new Scan.Gap(Path.of("restricted"), "Access denied")));
        assertEquals(Map.of("Depth limit reached", 60L, "Access denied", 2L), scan.gapCounts());
        assertEquals(10, scan.exclusionExamples().size());
        assertEquals(20, scan.total().unmeasured());
        assertEquals(10, scan.unmeasuredExamples().size());
        assertTrue(scan.hasGaps(deep));
        assertTrue(scan.hasGaps(Path.of("nested")));
        assertFalse(scan.hasGaps(deep.resolve("folder-59")));
        assertFalse(scan.partial(Path.of("sibling")));
    }

    @Test
    @EnabledOnOs({OS.MAC, OS.LINUX})
    void inaccessibleFolderIsReportedAndReadableSiblingIsCounted() throws IOException {
        var root = fixture();
        var denied = Files.createDirectory(root.resolve("restricted"));
        try {
            Files.setPosixFilePermissions(denied, PosixFilePermissions.fromString("---------"));
            assumeTrue(!Files.isReadable(denied), "This account can read mode-000 directories");
            assertThrows(IOException.class,
                    () -> read(denied));
            Files.write(root.resolve("accessible.txt"), new byte[33]);
            var scan = read(root);
            assertEquals(scan.get(Path.of("accessible.txt")).allocatedBytes(), scan.total().allocatedBytes());
            assertEquals(1, scan.total().files());
            assertEquals(Map.of("Access denied", 1L), scan.gapCounts());
            assertEquals(Path.of("restricted"), scan.gaps().getFirst().path());
            assertNull(scan.get(Path.of("restricted")));
        } finally {
            Files.delete(denied);
        }
    }

    @Test
    void defaultTraversalIndexesEveryBranchPastTheOldDepthLimit() throws IOException {
        var root = fixture();
        var trunk = Files.createDirectories(root.resolve("d/".repeat(127)));
        // Keep each leaf large enough to have its own allocation on NTFS.
        byte[] content = new byte[8192];
        new Random(1).nextBytes(content);
        for (int i = 0; i < 8; i++) {
            var branch = Files.createDirectories(trunk.resolve("branch-" + i).resolve("d/".repeat(65)));
            Files.write(branch.resolve("file.txt"), content);
        }
        var limited = new MetadataScanner(5000, 128).scan(root, p -> {
        });
        assertEquals(Map.of("Depth limit reached", 8L), limited.gapCounts(), () -> limited.gaps().toString());

        var scan = read(root);
        assertEquals(0, scan.missed());
        assertEquals(8, scan.total().files());
        assertEquals(scan.total().allocatedBytes(), scan.children(root.relativize(trunk)).stream()
                .mapToLong(Entry::allocatedBytes).sum());
        var leaf = root.relativize(trunk).resolve("branch-7").resolve("d/".repeat(65));
        Files.move(root.resolve("d"), root.resolve("moved"));
        var entry = scan.get(leaf.resolve("file.txt"));
        assertTrue(entry.visible());
        assertSame(entry, scan.children(leaf).getFirst());
        assertEquals(8, scan.children(root.relativize(trunk)).size());
    }

    @Test
    void wideFoldersKeepEveryFileAndCountDirectFilesOnce() {
        var b = new Scan.Builder(ROOT);
        b.folder(Scan.ROOT, DATE);
        for (int i = 0; i < 5000; i++) {
            b.file(Path.of(i + ".txt"), DATE, 1);
        }
        b.folder(Path.of(".hidden"), DATE);
        for (int i = 0; i < 100_001; i++) {
            b.file(Path.of(".hidden", i + ".jpg"), DATE, 0);
        }
        b.file(Path.of(".hidden/late.jpg"), DATE, 2048);
        b.file(Path.of("late.txt"), DATE, 4096);
        var scan = b.build(DATE, null);
        assertEquals(105_005, scan.entries().size());
        assertEquals(5002, scan.total().files());
        assertEquals(11_144, scan.total().allocatedBytes());
        assertEquals(9096, scan.totals().get(Category.DOCUMENTS));
        assertEquals(2048, scan.totals().get(Category.IMAGES));
        assertEquals("late.txt", scan.children(Scan.ROOT).getFirst().name());
        assertEquals(List.of(scan.get(Path.of(".hidden/late.jpg"))), scan.children(Path.of(".hidden")));
        assertEquals(5002, scan.children(Scan.ROOT).size());
        assertEquals(List.of(scan.get(Path.of(".hidden"))), scan.folders(Scan.ROOT));
        assertTrue(scan.folders(Path.of(".hidden")).isEmpty());
        assertEquals(scan.total().allocatedBytes(),
                scan.children(Scan.ROOT).stream().mapToLong(Entry::allocatedBytes).sum());
    }

    @Test
    void eachScanReadsTheCurrentContentsAtTheChosenPath() throws IOException {
        var root = fixture();
        var file = Files.write(root.resolve("file"), new byte[37]);
        var unchangedSize = Files.write(root.resolve("doc"), new byte[7]);
        var first = read(root);
        Files.move(file, root.resolve("renamed"));
        Files.setLastModifiedTime(unchangedSize, FileTime.from(DATE));
        Files.write(root.resolve("new"), new byte[10]);
        var refreshed = read(first.root());
        var oldItem = first.get(Path.of("doc"));
        assertNull(ItemPaths.of(refreshed, oldItem).fullPath());
        assertThrows(IOException.class, () -> MetadataScanner.location(refreshed, oldItem));
        assertNotNull(refreshed.get(Path.of("new")));
        assertNull(refreshed.get(Path.of("file")));
        assertNotNull(refreshed.get(Path.of("renamed")));
        assertEquals(DATE, refreshed.get(Path.of("doc")).modified());
        assertNull(first.get(Path.of("new")));

        Files.move(root, root.resolveSibling("earlier"));
        Files.createDirectory(root);
        assertTrue(read(first.root()).children(Scan.ROOT).isEmpty());
    }

    @Test
    void exactLongTotalsAndOverflowProtection() {
        var b = new Scan.Builder(ROOT);
        b.folder(Scan.ROOT, DATE);
        b.file(Path.of("large"), DATE, Long.MAX_VALUE);
        assertEquals(Long.MAX_VALUE, b.build(DATE, null).total().allocatedBytes());
        var invalid = new Scan.Builder(ROOT);
        invalid.folder(Scan.ROOT, DATE);
        invalid.file(Path.of("large"), DATE, Long.MAX_VALUE);
        invalid.file(Path.of("extra"), DATE, 1);
        assertThrows(ArithmeticException.class, () -> invalid.build(DATE, null));
    }
}
