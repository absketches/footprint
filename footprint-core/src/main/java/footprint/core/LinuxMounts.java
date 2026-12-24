package footprint.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/** Mount points in the current namespace, used only when statx has no usable mount ID. */
final class LinuxMounts {
    private LinuxMounts() {
    }

    static Set<Path> under(Path root, Charset encoding) throws IOException {
        // A mount elsewhere in the namespace can have an undecodable name.
        try (var stream = Files.newInputStream(Path.of("/proc/self/mountinfo"));
                var input = new BufferedReader(new InputStreamReader(stream, encoding))) {
            return read(root, input);
        }
    }

    static Set<Path> read(Path root, BufferedReader input) throws IOException {
        var points = new HashSet<Path>();
        for (String line; (line = input.readLine()) != null;) {
            // Field five is the mount point. Decode literal backslashes last.
            var fields = line.split(" ", 6);
            if (fields.length < 6) {
                throw new IOException("Incomplete mount information.");
            }
            try {
                var path = Path.of(fields[4].replace("\\040", " ").replace("\\011", "\t")
                        .replace("\\012", "\n").replace("\\134", "\\"));
                if (path.startsWith(root)) {
                    points.add(path);
                }
            } catch (InvalidPathException ignored) {
                // Native lookups also reject names that cannot round-trip through Path.
            }
        }
        return Set.copyOf(points);
    }

    static boolean crosses(Set<Path> points, Path target) {
        // Reveal requests can jump directly to a descendant.
        if (points.isEmpty()) {
            return false;
        }
        for (Path path = target; path != null; path = path.getParent()) {
            if (points.contains(path)) {
                return true;
            }
        }
        return false;
    }
}
