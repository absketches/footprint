package footprint.core;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;

/**
 * A row in the in-memory index. Only positive, measured allocations are visible.
 * Each hard-linked file contributes to the total at one path. Only folders have no category.
 */
public record Entry(Path parent, Path component, boolean folder, long files, Instant modified,
        long allocatedBytes, long unmeasured, long sharedPaths) {

    public static final Comparator<Entry> BY_SIZE = Comparator.comparingLong(Entry::allocatedBytes).reversed()
            .thenComparing(Entry::parent).thenComparing(Entry::component); // Largest first, with stable path ties

    static Entry file(Path parent, Path name, Instant modified, Allocation allocation) {
        if (allocation.status() == Allocation.Status.UNKNOWN) {
            return new Entry(parent, name, false, 0, modified, 0, 1, 0);
        }
        long bytes = allocation.bytes();
        return new Entry(parent, name, false, bytes > 0 ? 1 : 0, modified, bytes, 0, 0);
    }

    Entry shared() {
        return new Entry(parent, component, false, 0, modified, 0, 0, 1);
    }

    public Category category() {
        return folder ? null : Category.of(name());
    }

    public boolean visible() {
        return allocatedBytes > 0;
    }

    public Path path() {
        return parent.equals(Scan.ROOT) ? component : parent.resolve(component);
    }

    public String name() {
        return component.toString();
    }
}
