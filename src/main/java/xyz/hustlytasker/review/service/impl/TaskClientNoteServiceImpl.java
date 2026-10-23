package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.review.dto.response.TaskClientNoteResponse;
import xyz.hustlytasker.review.repository.TaskClientNoteRepository;
import xyz.hustlytasker.review.service.TaskClientNoteService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;

import java.util.List;

/**
 * UX core-flow B2 — see {@link TaskClientNoteService}. The guard is {@link TaskAccessGuard#loadTaskForCaller} at MEMBER: the
 * same check {@code TaskServiceImpl.getTask} runs (IDOR-generic 1125 for a stranger, a task in another workspace or another
 * editor's task; the agency's staff-access lock), so whoever may read the task — and so its {@code clientFeedback} — may
 * read its notes, and nobody else. No new reader.
 */
@Service
@RequiredArgsConstructor
public class TaskClientNoteServiceImpl implements TaskClientNoteService {

    private final TaskAccessGuard taskAccessGuard;
    private final TaskClientNoteRepository noteRepository;

    @Override
    @Transactional(readOnly = true)
    public List<TaskClientNoteResponse> list(String callerUserId, String taskId) {
        Task task = taskAccessGuard.loadTaskForCaller(callerUserId, taskId, WorkspaceRole.MEMBER).task();
        return noteRepository.findByWorkspaceIdAndTaskIdOrderByCreatedAtDescIdDesc(task.getWorkspaceId(), task.getId())
                .stream()
                .map(TaskClientNoteResponse::fromEntity)
                .toList();
    }
}
