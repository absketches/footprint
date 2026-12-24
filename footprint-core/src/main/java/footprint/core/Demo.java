package footprint.core;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.SplittableRandom;

/** Repeatable in-memory example. No demo paths are opened. */
public final class Demo {
    private Demo() {
    }

    public static Scan scan() {
        var b = new Scan.Builder(Path.of("My files"));
        Instant end = Instant.parse("2026-12-20T13:32:00Z");
        b.folder(Scan.ROOT, end);
        var random = new SplittableRandom(258);

        String[][] groups = {
                {"Pictures", "Iceland", "Family", "Camera roll", "Film scans", "Portraits"},
                {"Movies", "Road trips", "Short films", "Screen recordings", "Exports"},
                {"Projects", "Field notes", "Sound library", "Studio archive", "Website"},
                {"Music", "Albums", "Live sessions", "Recordings"},
                {"Downloads", "Archives", "Software", "Reading"},
                {"Documents", "Research", "Books", "Receipts"},
                {"Desktop", "Screenshots", "Notes"}
        };

        String[][] types = {
                {"jpg", "heic", "jpg", "tif", "png"},
                {"mov", "mp4", "mov", "mp4"},
                {"pdf", "wav", "zip", "js"},
                {"flac", "mp3", "wav"},
                {"zip", "dmg", "pdf"},
                {"pdf", "epub", "pdf"},
                {"png", "md"}
        };

        int[][] sizesMB = {
                {12400, 7860, 6200, 3700, 2240},
                {9800, 7400, 2950, 1650},
                {5250, 4800, 3550, 600},
                {4300, 2900, 2200},
                {3600, 2100, 500},
                {1950, 900, 250},
                {1520, 180}
        };

        int[][] ages = {
                {3, 92, 14, 2200, 410},
                {23, 720, 13, 455},
                {22, 400, 800, 95},
                {500, 198, 29},
                {9, 60, 110},
                {132, 520, 1990},
                {31, 33}
        };

        for (int i = 0; i < groups.length; i++) {
            Path folder = Path.of(groups[i][0]);
            b.folder(folder, end.minus(ages[i][0], ChronoUnit.DAYS));
            for (int j = 0; j < types[i].length; j++) {
                Path album = folder.resolve(groups[i][j + 1]);
                Instant modified = end.minus(ages[i][j], ChronoUnit.DAYS);
                b.folder(album, modified);
                int count = i == 1 ? 12 : 60 + random.nextInt(240);
                long total = sizesMB[i][j] * 1_000_000L;
                for (int n = 1; n <= count; n++) {
                    long size = total / (count + 1 - n);
                    if (n != count) {
                        size = (long) (size * random.nextDouble(.45, 1.55));
                    }
                    total -= size;
                    String name = album.getFileName() + " " + n + "." + types[i][j];
                    long blocks = (size + 4095) / 4096;
                    b.file(album.resolve(name), modified.minus(n / 4, ChronoUnit.DAYS), blocks * 4096);
                }
            }
        }
        return b.build(end, null);
    }
}
