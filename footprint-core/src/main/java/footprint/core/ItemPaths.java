package footprint.core;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/** A null target cannot be represented losslessly. Demo items offer only a name. */
public record ItemPaths(Path name, Path fullPath, boolean local) {

    private static final ItemPaths UNAVAILABLE = new ItemPaths(null, null, false); // Disable copy and reveal

    public static ItemPaths of(Scan scan, Entry item) {
        if (item == null) {
            return UNAVAILABLE;
        }
        var relative = item.path();
        if (scan.get(relative) != item) {
            return UNAVAILABLE;
        }
        var path = scan.root().resolve(relative);
        var name = path.getFileName();
        boolean local = path.isAbsolute();
        return new ItemPaths(representable(name) ? name : null,
                local && representable(path) ? path : null, local);
    }

    static boolean representable(Path path) {
        try {
            return path.equals(Path.of(path.toString()));
        } catch (InvalidPathException ex) {
            return false;
        }
    }
}
