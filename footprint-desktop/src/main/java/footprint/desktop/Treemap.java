package footprint.desktop;

import footprint.core.Entry;

import java.util.ArrayList;
import java.util.List;

/** Binary treemap. Input contains visible entries ordered by descending size and path. */
final class Treemap {
    private Treemap() {
    }

    static final int LIMIT = 64; // Maximum individual tiles before grouping
    static final double GUTTER = 3; // Inset on each edge in pixels
    private static final double MIN_SIDE = 2 * GUTTER + 16; // Room for a 16-pixel target

    record Tile(Entry entry, long others, long bytes, double x, double y, double width, double height) {
        boolean tooSmall() {
            return width < MIN_SIDE || height < MIN_SIDE;
        }

        boolean contains(double u, double v) {
            return u >= x + GUTTER && u < x + width - GUTTER
                    && v >= y + GUTTER && v < y + height - GUTTER;
        }
    }

    static List<Tile> layout(List<Entry> entries, double width, double height, long total) {
        if (width <= 0 || height <= 0 || total == 0) {
            return List.of();
        }
        var items = new ArrayList<Tile>();
        long remaining = total;
        for (var entry : entries) {
            long bytes = entry.allocatedBytes();
            if (items.size() == LIMIT || (!items.isEmpty() && (double) bytes * width * height / total < 500)) {
                break;
            }
            items.add(new Tile(entry, 0, bytes, 0, 0, 0, 0));
            remaining -= bytes;
            if (remaining == 0) {
                break;
            }
        }
        // An area cutoff alone misses thin strips next to a dominant file. Fold
        // the first unusable tile and everything smaller into one proportional group.
        while (true) {
            int individual = items.size();
            if (remaining > 0) {
                items.add(new Tile(null, entries.size() - individual, remaining, 0, 0, 0, 0));
            }
            place(items, 0, items.size(), total, 0, 0, width, height);
            int keep = 0;
            while (keep < individual && !items.get(keep).tooSmall()) {
                keep++;
            }
            if (keep >= individual) {
                return items;
            }
            remaining = 0;
            while (items.size() > keep) {
                remaining += items.removeLast().bytes();
            }
        }
    }

    private static void place(List<Tile> list, int from, int to, long total,
            double x, double y, double w, double h) {
        if (to == from + 1) {
            var t = list.get(from);
            list.set(from, new Tile(t.entry, t.others, total, x, y, w, h));
            return;
        }
        double half = total / 2.0;
        long first = list.get(from).bytes;
        int mid = from + 1;
        while (mid < to - 1 && first + list.get(mid).bytes / 2.0 <= half) {
            first += list.get(mid++).bytes;
        }
        double fraction = (double) first / total;
        double splitWidth = w >= h ? w * fraction : w;
        double splitHeight = w >= h ? h : h * fraction;
        place(list, from, mid, first, x, y, splitWidth, splitHeight);
        if (w >= h) {
            place(list, mid, to, total - first, x + splitWidth, y, w - splitWidth, h);
        } else {
            place(list, mid, to, total - first, x, y + splitHeight, w, h - splitHeight);
        }
    }
}
