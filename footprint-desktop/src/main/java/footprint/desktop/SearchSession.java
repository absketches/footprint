package footprint.desktop;

import javafx.animation.PauseTransition;
import javafx.concurrent.Task;
import javafx.concurrent.Worker.State;
import javafx.scene.control.TextField;
import javafx.util.Duration;

import java.util.function.Consumer;
import java.util.function.Supplier;

/** Search and folder grouping share one cancellable worker slot per explorer. */
final class SearchSession {
    private final PauseTransition typing = new PauseTransition(Duration.millis(175)); // Delay between edits
    private Task<?> task; // Only the current task may publish to the view

    SearchSession(TextField draft, Runnable submit) {
        // An equivalent edit leaves the current results and selection intact.
        draft.textProperty().addListener((o, old, text) -> typing.playFromStart());
        draft.setOnAction(event -> submit.run());
        typing.setOnFinished(event -> submit.run());
    }

    void stopTyping() {
        typing.stop();
    }

    <T> void submit(Supplier<T> operation, Consumer<T> succeeded, Runnable failed) {
        var next = new Task<T>() {
            @Override
            protected T call() {
                return operation.get();
            }
        };
        task = next;
        next.setOnSucceeded(event -> {
            if (task == next) {
                succeeded.accept(next.getValue());
            }
        });
        next.setOnFailed(event -> {
            if (task == next) {
                failed.run();
            }
        });
        Thread.startVirtualThread(next);
    }

    boolean failed() {
        return task != null && task.getState() == State.FAILED;
    }

    // During a scan, keep any results or error already shown in the previous view.
    void pause() {
        typing.stop();
        if (task == null || task.getState() == State.SUCCEEDED || failed()) {
            return;
        }
        // A worker can finish before its completion callback reaches the FX thread.
        var pending = task;
        task = null;
        pending.cancel(true);
    }

    void reset() {
        pause();
        task = null;
    }
}
