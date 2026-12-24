package footprint.desktop;

import footprint.core.Demo;
import footprint.core.Entry;
import footprint.core.Scan;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FileQueryTest {
    @Test
    void anySizeStillRequiresVisibleStorageAndThresholdsAreInclusive() {
        var name = Path.of("file");
        var hidden = new Entry(Scan.ROOT, name, false, 0, null, 0, 1, 0);
        var small = new Entry(Scan.ROOT, name, false, 1, null, 4096, 0, 0);
        var large = new Entry(Scan.ROOT, name, false, 1, null, 1_000_000_000, 0, 0);
        var filter = new Filter(null, Filter.Minimum.GB, null);
        assertFalse(Filter.ALL.matches(hidden, Instant.EPOCH));
        assertFalse(filter.matches(small, Instant.EPOCH));
        assertTrue(filter.matches(large, Instant.EPOCH));
    }

    @Test
    void ageUsesWholeDaysAtScanTimeAndKeepsFutureDatesUnknown() {
        var now = Instant.EPOCH;
        assertEquals(Filter.Age.UNKNOWN, Filter.Age.of(null, now));
        assertEquals(Filter.Age.UNKNOWN, Filter.Age.of(now.plusSeconds(1), now));
        assertEquals(Filter.Age.MONTH, Filter.Age.of(now.minus(30, ChronoUnit.DAYS), now));
        assertEquals(Filter.Age.YEAR, Filter.Age.of(now.minus(31, ChronoUnit.DAYS), now));
        assertEquals(Filter.Age.FIVE_YEARS, Filter.Age.of(now.minus(366, ChronoUnit.DAYS), now));
        assertEquals(Filter.Age.OLDER, Filter.Age.of(now.minus(1826, ChronoUnit.DAYS), now));
    }

    @Test
    void timeGroupsByAgeThenOrdersExactTimestampsWithSizeAsTheTiebreaker() {
        var date = Instant.EPOCH;
        var old = new Entry(Scan.ROOT, Path.of("old"), false, 1, date.minus(2000, ChronoUnit.DAYS), 512, 0, 0);
        var small = new Entry(Scan.ROOT, Path.of("a"), false, 1, date, 4096, 0, 0);
        var large = new Entry(Scan.ROOT, Path.of("b"), false, 1, date, 8192, 0, 0);
        var later = new Entry(Scan.ROOT, Path.of("c"), false, 1, date.plusSeconds(1), 16384, 0, 0);
        var future = new Entry(Scan.ROOT, Path.of("future"), false, 1, date.plusSeconds(2), 4096, 0, 0);
        var unknown = new Entry(Scan.ROOT, Path.of("d"), false, 1, null, 32768, 0, 0);
        var items = List.of(unknown, later, small, large, future, old);
        assertEquals(List.of(
                new TimeGroup(Filter.Age.OLDER, List.of(old)),
                new TimeGroup(Filter.Age.MONTH, List.of(large, small, later)),
                new TimeGroup(Filter.Age.UNKNOWN, List.of(future, unknown))),
                TimeGroup.groupByAge(items, date.plusSeconds(1)));
    }

    @Test
    void fullCaseFoldingKeepsDistinctLettersAndAccents() {
        assertTrue(CaseFold.key("ΚΟΣΜΟΣ.txt").contains(CaseFold.key("ΚΟΣΜΟΣ")));
        assertTrue(new FileQuery("Straße", Filter.ALL).sameSearch(new FileQuery("STRASSE", Filter.ALL)));
        assertFalse(new FileQuery("I", Filter.ALL).sameSearch(new FileQuery("ı", Filter.ALL)));
        assertFalse(new FileQuery("café", Filter.ALL).sameSearch(new FileQuery("cafe", Filter.ALL)));
    }

    @Test
    void ancestorNameMatchesEveryDescendantOnlyInThatBranch() {
        var scan = Demo.scan();
        var expected = scan.entries().stream().filter(Entry::visible)
                .filter(item -> item.path().startsWith("Pictures")).sorted(Entry.BY_SIZE).toList();
        assertEquals(expected, new FileQuery("PICTURES", Filter.ALL).search(scan).bySize());
        var descendants = expected.stream().filter(item -> !item.parent().equals(Scan.ROOT)).toList();
        assertEquals(descendants, new FileQuery("PICTURES" + File.separator, Filter.ALL).search(scan).bySize());

        // A partial path matches the folder itself and every file below it.
        var family = Path.of("Pictures", "Family");
        var branch = descendants.stream().filter(item -> item.path().startsWith(family)).toList();
        assertEquals(branch, new FileQuery("ures" + File.separator + "FAM", Filter.ALL).search(scan).bySize());
    }

    @Test
    void matchesNamesAndWholePathsAndHonorsCancellation() {
        var scan = Demo.scan();
        var query = new FileQuery("Road trips" + File.separator + "road trips 2.mov", Filter.ALL);
        var match = query.search(scan).bySize();
        assertEquals(1, match.size());
        assertEquals("Road trips 2.mov", match.getFirst().name());
        var fragment = String.join(File.separator, "ies", "Road trips", "road trips 2.");
        assertEquals(match, new FileQuery(fragment, Filter.ALL).search(scan).bySize());
        assertTrue(new FileQuery(File.separator + "trips 2.mov", Filter.ALL).search(scan).bySize().isEmpty());
        var folder = new FileQuery("ROAD TRIPS", Filter.ALL).search(scan).bySize();
        assertTrue(folder.containsAll(match));
        assertTrue(folder.stream().anyMatch(item -> item.folder()));
        assertEquals(folder, new FileQuery(File.separator + "ROAD TRIPS", Filter.ALL).search(scan).bySize());
        try {
            Thread.currentThread().interrupt();
            assertThrows(CancellationException.class, () -> query.search(scan));
        } finally {
            Thread.interrupted();
        }
    }
}
