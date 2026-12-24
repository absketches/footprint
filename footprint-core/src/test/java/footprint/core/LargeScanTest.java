package footprint.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

@EnabledIfSystemProperty(named = "footprint.largeFixture", matches = "true")
class LargeScanTest {
    @Test
    @EnabledOnOs({OS.MAC, OS.LINUX})
    void thousandsOfLinksDoNotMakeTheScanPartial(@TempDir Path temp) throws IOException {
        var root = temp.toRealPath();
        Files.write(root.resolve("program"), new byte[946]);
        for (int i = 0; i < 9_462; i++) {
            Files.createSymbolicLink(root.resolve("link-" + i), Path.of("program"));
        }
        var scanner = new MetadataScanner();
        var first = scanner.scan(root, p -> {
        });
        assertEquals(first.get(Path.of("program")).allocatedBytes(), first.total().allocatedBytes());
        assertEquals(1, first.total().files());
        assertEquals(0, first.missed());
        assertEquals(9_462, first.excluded());
        assertEquals(10, first.exclusionExamples().size());
    }

    @Test
    void defaultTraversalIncludesFoldersBeyondOneHundredThousandEntries(@TempDir Path temp) throws IOException {
        var root = temp.toRealPath();
        for (int i = 1; i <= 105; i++) {
            var dir = Files.createDirectory(root.resolve(".group-" + i));
            var original = Files.write(dir.resolve("first.txt"), new byte[8192 + i]);
            for (int j = 1; j < 960; j++) {
                Files.createLink(dir.resolve(j + ".txt"), original);
            }
        }
        var scan = new MetadataScanner().scan(root, p -> {
        });
        assertEquals(0, scan.missed());
        assertEquals(100_800 + 105 + 1, scan.entries().size());
        assertEquals(105, scan.total().files());
        assertEquals(105, scan.children(Scan.ROOT).size());
        assertEquals(100_800 - 105, scan.total().sharedPaths());
        assertEquals(0, scan.total().unmeasured());
        assertEquals(scan.total().allocatedBytes(), scan.totals().get(Category.DOCUMENTS));
        for (int i = 1; i <= 105; i++) {
            var folder = scan.get(Path.of(".group-" + i));
            assertEquals(1, folder.files());
            assertEquals(1, scan.children(folder.path()).size());
            assertEquals(folder.allocatedBytes(), scan.children(folder.path()).getFirst().allocatedBytes());
        }
    }
}
