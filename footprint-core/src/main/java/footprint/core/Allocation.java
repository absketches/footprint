package footprint.core;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

/** Only files with multiple hard links need a key during traversal. */
record Allocation(long bytes, Object linkKey, Status status) {
    enum Status {
        MEASURED,
        UNKNOWN,
        OTHER_MOUNT
    }

    static final Allocation UNKNOWN = new Allocation(0, null, Status.UNKNOWN); // No reliable allocation reading
    static final Allocation OTHER_MOUNT = new Allocation(0, null, Status.OTHER_MOUNT); // Outside the scan volume

    static Allocation measured(long bytes, int links, Object id) {
        if (bytes < 0 || links < 1 || (links > 1 && id == null)) {
            return UNKNOWN;
        }
        return new Allocation(bytes, links > 1 ? id : null, Status.MEASURED);
    }

    interface Reader extends AutoCloseable {
        Allocation read(Path path);

        default BasicFileAttributes attributes(Path path) throws IOException {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        }

        default Object directoryId(Path path, BasicFileAttributes attrs) throws IOException {
            return attrs.fileKey();
        }

        /** Return true only if a single lookup verified every component without following links. */
        default boolean directoryWithoutLinks(Path directory) {
            return false;
        }

        default boolean sameMount(FileStore rootStore, Path path) throws IOException {
            return rootStore.equals(Files.getFileStore(path));
        }

        /** A reveal can jump to an entry without visiting its parent directories first. */
        default boolean sameMountForReveal(FileStore rootStore, Path path) throws IOException {
            return sameMount(rootStore, path);
        }

        @Override
        default void close() {
        }
    }

    static Reader open(Path root, FileStore store) throws IOException {
        String os = System.getProperty("os.name");
        if (os.equals("Linux")) {
            return LinuxAllocation.open(root, store);
        }
        try {
            if (os.startsWith("Mac")) {
                return MacAllocation.open();
            }
        } catch (LinkageError | RuntimeException unavailable) {
            // The native API is optional. Preserve mount checks in the fallback.
        }
        return path -> sameStore(store, path) ? UNKNOWN : OTHER_MOUNT;
    }

    static boolean sameStore(FileStore store, Path file) {
        try {
            return store.equals(Files.getFileStore(file));
        } catch (IOException | SecurityException ex) {
            return false;
        }
    }
}
