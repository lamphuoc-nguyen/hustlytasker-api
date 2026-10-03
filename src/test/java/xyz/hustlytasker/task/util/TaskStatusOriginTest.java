package xyz.hustlytasker.task.util;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.task.entity.TaskStatusHistory.ActorType;
import xyz.hustlytasker.task.entity.TaskStatusHistory.Trigger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Spec v2 §8/§14 — bulk and AI declare themselves to the single-task paths they call. */
class TaskStatusOriginTest {

    @Test
    void withoutAnOriginTheCallersOwnDefaultApplies() {
        assertEquals(Trigger.MANUAL, TaskStatusOrigin.triggerOr(Trigger.MANUAL));
        assertEquals(ActorType.USER, TaskStatusOrigin.actorTypeOr(ActorType.USER));
    }

    @Test
    void insideACallTheDeclaredOriginIsSeen() {
        Trigger seen = TaskStatusOrigin.call(Trigger.BULK, ActorType.USER, () -> TaskStatusOrigin.triggerOr(Trigger.MANUAL));
        assertEquals(Trigger.BULK, seen);
    }

    @Test
    void theOutermostCallerWins() {
        // MCP (AI) -> bulk service (BULK) -> TaskServiceImpl: the move is the AI's.
        String seen = TaskStatusOrigin.call(Trigger.AI, ActorType.AI, () -> TaskStatusOrigin.call(Trigger.BULK, ActorType.USER,
                () -> TaskStatusOrigin.triggerOr(Trigger.MANUAL) + "/" + TaskStatusOrigin.actorTypeOr(ActorType.USER)));
        assertEquals("AI/AI", seen);
    }

    @Test
    void theOriginIsGoneAfterTheCallEvenWhenItThrew() {
        assertThrows(IllegalStateException.class, () -> TaskStatusOrigin.call(Trigger.BULK, ActorType.USER, () -> {
            throw new IllegalStateException("row failed");
        }));
        assertEquals(Trigger.MANUAL, TaskStatusOrigin.triggerOr(Trigger.MANUAL), "a leaked origin would mislabel the next request");
        assertEquals(ActorType.USER, TaskStatusOrigin.actorTypeOr(ActorType.USER));
    }
}
