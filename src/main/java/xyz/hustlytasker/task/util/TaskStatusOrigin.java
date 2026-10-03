package xyz.hustlytasker.task.util;

import xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger;

import java.util.function.Supplier;

/**
 * Spec v2 §8/§14 — "the same rules, and the same history, on every path": bulk and AI/MCP do not have status paths of their
 * own, they call the single-task services ({@code TaskService.updateTaskStatus}, {@code assignTask}...). Those services
 * cannot tell from their arguments that they run inside a bulk move or for an AI, so the outer caller declares it here and
 * the services read it back when they record history ({@link #triggerOr}, {@link #actorTypeOr}).
 *
 * <p>Thread-bound and synchronous on purpose: every caller runs the work on its own thread (bulk = one proxy call per task,
 * MCP = one tool call), and the value is always removed in {@code finally}. Work handed to another thread (an
 * AFTER_COMMIT listener, a scheduler) does not inherit it — those paths name their own trigger.
 *
 * <p><b>The outermost caller wins:</b> an AI calling {@code bulk_update_status} reaches the bulk service, which declares
 * BULK — but the move was the AI's, so AI stays.
 */
public final class TaskStatusOrigin {

    private record Origin(Trigger trigger, ActorType actorType) {
    }

    private static final ThreadLocal<Origin> CURRENT = new ThreadLocal<>();

    private TaskStatusOrigin() {
    }

    /** Runs {@code body} with this origin, unless an outer caller already declared one. */
    public static <T> T call(Trigger trigger, ActorType actorType, Supplier<T> body) {
        if (CURRENT.get() != null) {
            return body.get();
        }
        CURRENT.set(new Origin(trigger, actorType));
        try {
            return body.get();
        } finally {
            CURRENT.remove();
        }
    }

    /** The declared trigger, or {@code fallback} when the call came straight from a person (REST). */
    public static Trigger triggerOr(Trigger fallback) {
        Origin origin = CURRENT.get();
        return origin != null && origin.trigger() != null ? origin.trigger() : fallback;
    }

    /** The declared actor type, or {@code fallback}. */
    public static ActorType actorTypeOr(ActorType fallback) {
        Origin origin = CURRENT.get();
        return origin != null && origin.actorType() != null ? origin.actorType() : fallback;
    }
}
