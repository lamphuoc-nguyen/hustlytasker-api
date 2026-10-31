package xyz.hustlytasker.task.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.response.TagCategoryResponse;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Task-table tags: change one owned tag while preserving every other person's tags. */
@Service
@RequiredArgsConstructor
public class TaskTableFieldsService {
    private final TaskAccessGuard guard;
    private final JdbcTemplate db;
    private final EntitlementsService entitlements;
    private final TaskRepository tasks;

    @Transactional(readOnly = true)
    public List<TagCategoryResponse> tags(String caller, String taskId) {
        var task = guard.loadTaskForCaller(caller, taskId, WorkspaceRole.MEMBER).task();
        // TaskTag has no tenant column: authorize the task above and constrain the tag's workspace here.
        return db.query("SELECT c.id,c.name,c.\"createdAt\" FROM \"TagCategory\" c JOIN \"TaskTag\" t ON t.\"tagCategoryId\"=c.id WHERE t.\"taskId\"=? AND c.\"workspaceId\"=? ORDER BY c.\"createdAt\",c.id",
                (r,n) -> TagCategoryResponse.builder().id(r.getString("id")).name(r.getString("name"))
                        .createdAt(r.getTimestamp("createdAt").toLocalDateTime()).build(), taskId, task.getWorkspaceId());
    }

    /**
     * {@link #tags} for a list's rows of one folder, in one query: the list has already decided which tasks the caller may read.
     * A task with no tag is simply absent.
     */
    @Transactional(readOnly = true)
    public Map<String, List<TagCategoryResponse>> tagsByTask(String workspaceId, Collection<String> taskIds) {
        if (taskIds.isEmpty()) return Map.of();
        Map<String, List<TagCategoryResponse>> byTask = new HashMap<>();
        db.query("SELECT t.\"taskId\",c.id,c.name,c.\"createdAt\" FROM \"TagCategory\" c JOIN \"TaskTag\" t ON t.\"tagCategoryId\"=c.id WHERE t.\"taskId\" = ANY(?) AND c.\"workspaceId\"=? ORDER BY c.\"createdAt\",c.id",
                ps -> {
                    ps.setArray(1, ps.getConnection().createArrayOf("text", taskIds.toArray()));
                    ps.setString(2, workspaceId);
                }, rs -> {
                    byTask.computeIfAbsent(rs.getString("taskId"), id -> new ArrayList<>()).add(TagCategoryResponse.builder()
                            .id(rs.getString("id")).name(rs.getString("name"))
                            .createdAt(rs.getTimestamp("createdAt").toLocalDateTime()).build());
                });
        return byTask;
    }

    @Transactional
    public List<TagCategoryResponse> changeTag(String caller, String taskId, String tagId, boolean present) {
        var task = guard.loadTaskForCaller(caller, taskId, WorkspaceRole.ADMIN).task();
        var ws = guard.loadActiveWorkspace(task.getWorkspaceId());
        entitlements.assertWriteAllowed(ws.getProfileId());
        db.queryForList("SELECT id FROM \"Task\" WHERE id=? AND \"workspaceId\"=? FOR UPDATE", String.class, taskId, ws.getId());
        var owned = db.queryForList("SELECT id FROM \"TagCategory\" WHERE id=? AND \"userId\"=? AND \"workspaceId\"=?", String.class, tagId, caller, ws.getId());
        if (owned.isEmpty()) throw new AppException(ErrorCode.TAG_NOT_OWNED);
        if (present) db.update("INSERT INTO \"TaskTag\" (id,\"taskId\",\"tagCategoryId\") VALUES (?,?,?) ON CONFLICT (\"taskId\",\"tagCategoryId\") DO NOTHING", UUID.randomUUID().toString(),taskId,tagId);
        else db.update("DELETE FROM \"TaskTag\" WHERE \"taskId\"=? AND \"tagCategoryId\"=?",taskId,tagId);
        tasks.enableProperties(taskId, new String[]{"TAGS"});
        return tags(caller,taskId);
    }
}
