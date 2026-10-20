package xyz.hustlytasker.review.service.impl;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import xyz.hustlytasker.review.entity.TaskClientNote;
import xyz.hustlytasker.review.portal.ClientDeliverableQuery;
import xyz.hustlytasker.review.repository.TaskClientNoteRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UX core-flow B2 — one PORTAL note row per saved note, naming the version the portal card shows the client for that task
 * (the deliverable lookup, scoped to the task's workspace), the client's name and the time; no version when the card shows
 * none.
 */
class ClientNoteRecorderImplTest {

    private final TaskClientNoteRepository notes = mock(TaskClientNoteRepository.class);
    private final ClientDeliverableQuery deliverables = mock(ClientDeliverableQuery.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-21T08:30:00Z"), ZoneOffset.UTC);
    private final ClientNoteRecorderImpl recorder = new ClientNoteRecorderImpl(notes, deliverables, clock);

    private TaskClientNote saved() {
        ArgumentCaptor<TaskClientNote> row = ArgumentCaptor.forClass(TaskClientNote.class);
        verify(notes).saveAndFlush(row.capture());
        return row.getValue();
    }

    @Test
    void theNoteNamesTheVersionThePortalShows() {
        when(deliverables.shownVersions(List.of("ws-1"), List.of("task-1"))).thenReturn(Map.of("task-1",
                new ClientDeliverableQuery.ShownVersion("asset-1", "v-3", 3)));

        recorder.recordPortalNote("ws-1", "task-1", "The logo is too small", "  Brand A  ");

        TaskClientNote row = saved();
        assertNotNull(row.getId());
        assertEquals("task-1", row.getTaskId());
        assertEquals("ws-1", row.getWorkspaceId());
        assertEquals(TaskClientNote.SOURCE_PORTAL, row.getSource());
        assertEquals("The logo is too small", row.getBody());
        assertEquals("Brand A", row.getAuthorLabel());
        assertEquals("asset-1", row.getAssetId());
        assertEquals("v-3", row.getVersionId());
        assertEquals(3, row.getVersionNumber());
        assertEquals(LocalDateTime.of(2026, 10, 21, 8, 30), row.getCreatedAt());
    }

    @Test
    void noDeliverableOnTheCardMeansNoVersion_andNoClientNameMeansNoLabel() {
        when(deliverables.shownVersions(List.of("ws-1"), List.of("task-1"))).thenReturn(Map.of());

        recorder.recordPortalNote("ws-1", "task-1", "The link does not open", " ");

        TaskClientNote row = saved();
        assertNull(row.getAssetId());
        assertNull(row.getVersionId());
        assertNull(row.getVersionNumber());
        assertNull(row.getAuthorLabel());
        assertEquals("The link does not open", row.getBody());
    }
}
