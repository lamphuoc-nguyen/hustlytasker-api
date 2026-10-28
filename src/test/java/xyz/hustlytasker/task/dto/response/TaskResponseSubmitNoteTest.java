package xyz.hustlytasker.task.dto.response;

import org.junit.jupiter.api.Test;
import xyz.hustlytasker.task.entity.ProductLinkSource;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.scope.MoneyVisibility;
import xyz.hustlytasker.task.util.TaskFieldMasker;
import xyz.hustlytasker.task.util.TaskStatusCatalog;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * UX core-flow B4r — the staff task payload carries the submit note (note, time, author) and who wrote the delivery link.
 * Neither is money: the masker leaves them for every reader of the task, a reader without Money included.
 */
class TaskResponseSubmitNoteTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 10, 21, 9, 30);

    private static Task task(ProductLinkSource source, String note) {
        return Task.builder().id("t-1").title("T").workspaceId("ws-1").status(TaskStatusCatalog.REVIEW_A2)
                .assigneeId("editor-1").productLink("https://drive.example/cut").productLinkSource(source)
                .submitNote(note).submitNoteAt(note == null ? null : AT).submitNoteById(note == null ? null : "editor-1")
                .build();
    }

    @Test
    void theSubmitNoteAndTheLinkSourceAreMapped() {
        TaskResponse response = TaskResponse.fromEntity(task(ProductLinkSource.EDITOR, "Colour fixed in the intro"));

        assertEquals("Colour fixed in the intro", response.getSubmitNote());
        assertEquals(AT, response.getSubmitNoteAt());
        assertEquals("editor-1", response.getSubmitNoteById());
        assertEquals(ProductLinkSource.EDITOR, response.getProductLinkSource());
    }

    @Test
    void everySourceAndNoneMapAsIs() {
        for (ProductLinkSource source : ProductLinkSource.values()) {
            assertEquals(source, TaskResponse.fromEntity(task(source, null)).getProductLinkSource());
        }
        TaskResponse none = TaskResponse.fromEntity(task(null, null));
        assertNull(none.getProductLinkSource());
        assertNull(none.getSubmitNote());
        assertNull(none.getSubmitNoteAt());
        assertNull(none.getSubmitNoteById());
    }

    /** Not money: an Editor reading another way in (no VIEW_MONEY, not the assignee) still gets them. */
    @Test
    void theMaskerNeverHidesThem() {
        TaskResponse masked = TaskFieldMasker.mask(TaskResponse.fromEntity(task(ProductLinkSource.MANAGER, "Ready")),
                MoneyVisibility.none("someone-else"), false);

        assertEquals("Ready", masked.getSubmitNote());
        assertEquals(ProductLinkSource.MANAGER, masked.getProductLinkSource());
        assertNull(masked.getWageVND(), "money is still masked as before");
    }
}
