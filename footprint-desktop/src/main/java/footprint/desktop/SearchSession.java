package footprint.desktop;

import footprint.core.Scan;
import javafx.animation.PauseTransition;
import javafx.concurrent.Task;
import javafx.concurrent.Worker.State;
import javafx.scene.control.TextField;
import javafx.util.Duration;

/** One search per explorer. The completed task holds both result orders or the failure to retry. */
final class SearchSession {
    private final PauseTransition typing = new PauseTransition(Duration.millis(175)); // Delay between edits
    private Task<FileQuery.Matches> task; // Only the current task may publish to the view

    SearchSession(TextField draft, Runnable submit) {
        // An equivalent edit leaves the current results and selection intact.
        draft.textProperty().addListener((o, old, text) -> typing.playFromStart());
        draft.setOnAction(event -> submit.run());
        typing.setOnFinished(event -> submit.run());
    }

    void stopTyping() {
        typing.stop();
    }

    void find(Scan scan, FileQuery query, Runnable succeeded, Runnable failed) {
        var next = new Task<FileQuery.Matches>() {
            @Override
            protected FileQuery.Matches call() {
                return query.search(scan);
            }
        };
        task = next;
        next.setOnSucceeded(event -> {
            if (task == next) {
                succeeded.run();
            }
        });
        next.setOnFailed(event -> {
            if (task == next) {
                failed.run();
            }
        });
        Thread.startVirtualThread(next);
    }

    FileQuery.Matches matches() {
        return task.getValue();
    }

    boolean failed() {
        return task != null && task.getState() == State.FAILED;
    }

    boolean interrupted(FileQuery applied) {
        return !applied.empty() && task == null;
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
