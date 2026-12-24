package footprint.core;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/** A rough synthetic baseline, separate from the correctness tests and actual filesystem I/O. */
public final class Measure {
    private static Scan sample(int count) {
        var time = Instant.parse("2026-01-01T12:00:00Z");
        var builder = new Scan.Builder(Path.of("fixture"));
        builder.folder(Scan.ROOT, time);
        for (int i = 0; i < count; i++) {
            var parent = Path.of("folder-" + i / 100);
            if (i % 100 == 0) {
                builder.folder(parent, time);
            }
            builder.file(parent.resolve(i + ".jpg"), time, 8192);
        }
        return builder.build(time, null);
    }

    public static void main(String[] args) {
        System.out.printf("%s %s, Java %s, %d processors, %d MiB heap limit%n",
                System.getProperty("os.name"), System.getProperty("os.arch"), Runtime.version(),
                Runtime.getRuntime().availableProcessors(), Runtime.getRuntime().maxMemory() / (1024 * 1024));
        if (List.of(args).contains("--million")) {
            long start = System.nanoTime();
            var first = million();
            long elapsed = System.nanoTime() - start;
            System.gc();
            var runtime = Runtime.getRuntime();
            long used = runtime.totalMemory() - runtime.freeMemory();
            System.out.printf(Locale.ROOT, "%d files, %.1f ms, %.1f MiB heap in use after GC%n",
                    first.total().files(), elapsed / 1e6, used / 1048576.0);
            return;
        }
        for (int count : List.of(1000, 10_000, 100_000)) {
            long start = System.nanoTime();
            var scan = sample(count);
            System.out.printf(Locale.ROOT, "%d files, built and indexed in %.1f ms%n",
                    scan.total().files(), (System.nanoTime() - start) / 1e6);
        }
    }

    private static Scan million() {
        var time = Instant.parse("2026-01-01T12:00:00Z");
        var builder = new Scan.Builder(Path.of("fixture"));
        builder.folder(Scan.ROOT, time);
        int files = 0;
        for (int i = 0; i < 100; i++) {
            var group = Path.of("group-" + i);
            builder.folder(group, time);
            for (int j = 0; j < 100; j++) {
                var dir = group.resolve("nested-" + j);
                builder.folder(dir, time);
                for (int k = 0; k < 100; k++) {
                    files++;
                    builder.file(dir.resolve("image-" + files + ".jpg"), time.plusSeconds(files),
                            ((files + 4095) / 4096) * 4096L);
                }
            }
        }
        var result = builder.build(time, null);
        var leaf = Path.of("group-99", "nested-99");
        if (result.total().sharedPaths() != 0 || result.total().files() != 1_000_000
                || result.total().allocatedBytes() != 502_049_013_760L
                || result.children(Scan.ROOT).size() != 100
                || result.totals().get(Category.IMAGES) != result.total().allocatedBytes()
                || result.children(leaf).size() != 100
                || result.children(leaf).getFirst().allocatedBytes() != 1_003_520
                || result.get(leaf.resolve("image-1000000.jpg")).allocatedBytes() != 1_003_520) {
            throw new AssertionError("Index accounting mismatch");
        }
        return result;
    }
}
