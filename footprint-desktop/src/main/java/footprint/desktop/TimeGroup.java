package footprint.desktop;

import footprint.core.Entry;
import footprint.core.ScanBudget;
import footprint.desktop.Filter.Age;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

/** Direct children in one modification age range, ordered oldest first. */
record TimeGroup(Age age, List<Entry> items) {
    private static final List<Age> ORDER = List.of(
            Age.OLDER, Age.FIVE_YEARS, Age.YEAR, Age.MONTH, Age.UNKNOWN); // Unknown dates come last

    static List<TimeGroup> groupByAge(List<Entry> children, Instant observed) {
        var buckets = new EnumMap<Age, List<Entry>>(Age.class);
        for (var entry : children) {
            ScanBudget.DEFAULT.checkCancelled();
            var age = Age.of(entry.modified(), observed);
            buckets.computeIfAbsent(age, ignored -> new ArrayList<>()).add(entry);
        }

        var groups = new ArrayList<TimeGroup>();
        var oldest = ScanBudget.DEFAULT.interruptible(FileQuery.OLDEST_FIRST);
        for (var age : ORDER) {
            var items = buckets.get(age);
            if (items != null) {
                items.sort(oldest);
                groups.add(new TimeGroup(age, items));
            }
        }
        return groups;
    }
}
