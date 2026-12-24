package footprint.desktop;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ItemActionsTest {
    @Test
    void resolvesTheContainingDirectoryForFilesAndFolders(@TempDir Path temp) throws IOException {
        var parent = Files.createDirectory(temp.resolve("Café, 山 & photos"));
        var file = Files.createFile(parent.resolve("receipt.pdf"));
        var folder = Files.createDirectory(parent.resolve("d".repeat(240)));

        assertEquals(parent, ItemActions.containingFolder(file));
        assertEquals(parent, ItemActions.containingFolder(folder));
        assertThrows(IOException.class, () -> ItemActions.containingFolder(file.resolve("child")));
    }
}
