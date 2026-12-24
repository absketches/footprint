package footprint.desktop;

import footprint.core.Entry;
import footprint.core.Scan;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreemapTest {
    private static Entry item(int index, long bytes) {
        return new Entry(Scan.ROOT, Path.of("file-" + index), false, bytes == 0 ? 0 : 1, null, bytes, 0, 0);
    }

    @Test
    void conservesAreaAndHasNoOverlap() {
        for (int count : List.of(1, 2, 13, 75, 12000)) {
            var data = IntStream.rangeClosed(1, count).mapToObj(i -> item(i, i))
                    .sorted(Comparator.comparingLong(Entry::allocatedBytes).reversed()).toList();
            long total = (long) count * (count + 1) / 2;
            var tiles = Treemap.layout(data, 710, 530, total);
            assertEquals(tiles, Treemap.layout(data, 710, 530, total));
            assertEquals(total, tiles.stream().mapToLong(Treemap.Tile::bytes).sum());
            assertTrue(tiles.size() <= Treemap.LIMIT + 1);
            assertEquals(count, tiles.stream().mapToLong(t -> t.entry() == null ? t.others() : 1).sum());
            for (var a : tiles) {
                assertTrue(a.x() >= 0 && a.y() >= 0);
                assertTrue(a.x() + a.width() <= 710.00001 && a.y() + a.height() <= 530.00001);
                assertEquals((double) a.bytes() / total, a.width() * a.height() / (710 * 530), 1e-10);
                for (var b : tiles) {
                    if (a == b) {
                        continue;
                    }
                    assertTrue(a.x() + a.width() <= b.x() + 1e-6 || b.x() + b.width() <= a.x() + 1e-6
                            || a.y() + a.height() <= b.y() + 1e-6 || b.y() + b.height() <= a.y() + 1e-6);
                }
            }
        }
    }

    @Test
    void narrowRemainderIsGroupedEvenWhenItsAreaExceedsTheCutoff() {
        var entries = List.of(item(1, 995), item(2, 3), item(3, 2));
        var tiles = Treemap.layout(entries, 800, 400, 1000);
        assertEquals(entries.getFirst(), tiles.getFirst().entry());
        var group = tiles.getLast();
        assertEquals(2, group.others());
        assertEquals(5, group.bytes());
        assertEquals(4, group.width(), 1e-8);
        assertTrue(group.tooSmall());
    }

    @Test
    void emptyAndZeroHaveNoAreaAndGuttersDoNotSelect() {
        assertTrue(Treemap.layout(List.of(), 500, 400, 0).isEmpty());
        assertTrue(Treemap.layout(List.of(item(1, 0)), 500, 400, 0).isEmpty());
        var tile = Treemap.layout(List.of(item(1, 100), item(2, 0)), 500, 400, 100).getFirst();
        assertTrue(tile.contains(100, 50));
        assertFalse(tile.contains(1, 50));
        assertFalse(tile.contains(499, 50));
        assertFalse(tile.contains(100, -10));
    }
}
