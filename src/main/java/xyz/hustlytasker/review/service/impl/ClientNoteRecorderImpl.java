package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.entity.TaskClientNote;
import xyz.hustlytasker.review.portal.ClientDeliverableQuery;
import xyz.hustlytasker.review.portal.ClientNoteRecorder;
import xyz.hustlytasker.review.repository.TaskClientNoteRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * UX core-flow B2 — see {@link ClientNoteRecorder}. The version is the one the portal card shows the client for this task
 * ({@link ClientDeliverableQuery#shownVersions}, the rule of the card itself: the latest output the client was sent, at the
 * version they saw), so the note
 * names what the client was looking at. No deliverable (a link-only task, or nothing sent yet): the version stays null.
 */
@Service
@RequiredArgsConstructor
public class ClientNoteRecorderImpl implements ClientNoteRecorder {

    private final TaskClientNoteRepository noteRepository;
    private final ClientDeliverableQuery deliverableQuery;
    private final Clock clock;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordPortalNote(String workspaceId, String taskId, String body, String authorLabel) {
        // Ids only (no media signing): the client's decision never depends on the poster token service.
        ClientDeliverableQuery.ShownVersion shown = deliverableQuery.shownVersions(List.of(workspaceId), List.of(taskId))
                .get(taskId);
        // Flushed at once (F17-1): the decision's later bulk updates clear the persistence context, which would drop an
        // insert still waiting in it.
        noteRepository.saveAndFlush(TaskClientNote.builder()
                .id(UUID.randomUUID().toString())
                .taskId(taskId)
                .workspaceId(workspaceId)
                .source(TaskClientNote.SOURCE_PORTAL)
                .body(body)
                .authorLabel(authorLabel == null || authorLabel.isBlank() ? null : authorLabel.strip())
                .assetId(shown == null ? null : shown.assetId())
                .versionId(shown == null ? null : shown.versionId())
                .versionNumber(shown == null ? null : shown.versionNumber())
                .createdAt(LocalDateTime.now(clock))
                .build());
    }
}
