package footprint.core;

import java.util.Comparator;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Cancellation and heap checks shared by traversal and indexing. */
public final class ScanBudget {
    public static final class InsufficientMemory extends RuntimeException {}

    public static final ScanBudget DEFAULT = new ScanBudget(() -> false); // Cancel on thread interruption only
    private static final long MIB = 1024L * 1024; // Unit for heap reserves

    private final BooleanSupplier cancelled; // Optional caller cancellation signal

    ScanBudget(BooleanSupplier cancelled) {
        this.cancelled = cancelled;
    }

    public void checkCancelled() {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
            throw new CancellationException();
        }
    }

    public <T> Comparator<T> interruptible(Comparator<T> order) {
        return (a, b) -> {
            checkCancelled();
            return order.compare(a, b);
        };
    }

    void require(long pending) {
        checkCancelled();
        Runtime heap = Runtime.getRuntime();
        long reserve = Math.min(96 * MIB, heap.maxMemory() / 8);
        if (available(heap) - reserve >= pending) {
            return;
        }
        // A busy walk creates many short-lived paths. Recheck once under pressure.
        heap.gc();
        if (available(heap) - reserve < pending) {
            throw new InsufficientMemory();
        }
    }

    private static long available(Runtime heap) {
        return heap.maxMemory() - heap.totalMemory() + heap.freeMemory();
    }
}
