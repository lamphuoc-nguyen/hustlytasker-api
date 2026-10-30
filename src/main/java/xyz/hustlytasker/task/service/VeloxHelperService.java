package xyz.hustlytasker.task.service;

import xyz.hustlytasker.task.dto.response.AssigneeSuggestionResponse;
import xyz.hustlytasker.task.dto.response.LastTaskNoteResponse;


/**
 * AF F6 (OPEN_ITEMS N48 (3), D-AF-26 + D-AF-27) — hai helper chỉ-đọc của màn tạo task nhanh Velox. Cả hai: Workspace ADMIN + tính năng
 * {@code VELOX} (cùng màn với {@code createTaskBatch}); GRACE vẫn đọc được. {@code null} = không có gì để trả.
 */
public interface VeloxHelperService {

    LastTaskNoteResponse lastTaskNote(String callerUserId, String workspaceId, Integer clientId);

    /** V108: the deadline fields as the task API takes them ({@code TaskDeadlines.parse}); all null = now. */
    AssigneeSuggestionResponse suggestAssignee(String callerUserId, String workspaceId, String deadline, String deadlineDate,
                                               Boolean deadlineAllDay, String deadlineTimeZone);
}
