package footprint.desktop;

import footprint.core.Category;
import footprint.core.Entry;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

record Filter(Category category, Minimum minimum, Age age) {

    static final Filter ALL = new Filter(null, Minimum.ANY, null); // Any measured file or folder

    enum Minimum {
        ANY(0, "Any positive size"),
        MB(1_000_000, "At least 1 MB"),
        HUNDRED_MB(100_000_000, "At least 100 MB"),
        GB(1_000_000_000, "At least 1 GB");

        final long bytes; // Inclusive allocation threshold
        private final String label; // Size filter option

        Minimum(long bytes, String label) {
            this.bytes = bytes;
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    enum Age {
        MONTH("≤ 30 days"),
        YEAR("31–365 days"),
        FIVE_YEARS("1–5 years"),
        OLDER("Over 5 years"),
        UNKNOWN("Unknown");

        private final String label; // Shared by Time and the filter dialog

        Age(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }

        static Age of(Instant modified, Instant observed) {
            if (modified == null || modified.isAfter(observed)) {
                return UNKNOWN;
            }
            long days = ChronoUnit.DAYS.between(modified, observed);
            if (days <= 30) {
                return MONTH;
            }
            if (days <= 365) {
                return YEAR;
            }
            return days <= 1825 ? FIVE_YEARS : OLDER;
        }
    }

    Filter withCategory(Category next) {
        return new Filter(next, minimum, age);
    }

    boolean matches(Entry item, Instant observed) {
        return item.visible() && item.allocatedBytes() >= minimum.bytes
                && (category == null || !item.folder() && category == item.category())
                && (age == null || age == Age.of(item.modified(), observed));
    }

    String describe() {
        return (category == null ? "All types" : category) + "   ·   " + minimum
                + "   ·   " + (age == null ? "Any date" : age);
    }
}
