package xyz.hustlytasker.review.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import xyz.hustlytasker.review.entity.TaskClientNote;

import java.util.List;

/**
 * V101 (UX core-flow B2) — the client notes of a task. Written only inside this module ({@code ClientNoteRecorderImpl});
 * {@code workspaceId} leads every read so a task id taken from elsewhere can never reach another workspace's notes
 * (WorkspaceScopedRepositoryTest).
 */
@Repository
public interface TaskClientNoteRepository extends JpaRepository<TaskClientNote, String> {

    /** Newest first; equal times (a back-filled row and a real one) fall back to the id, so the order is stable. */
    List<TaskClientNote> findByWorkspaceIdAndTaskIdOrderByCreatedAtDescIdDesc(String workspaceId, String taskId);
}
