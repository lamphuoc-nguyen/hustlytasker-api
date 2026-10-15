package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.util.TaskProperties;
import xyz.hustlytasker.task.service.TaskService;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.billing.service.EntitlementsService;
import java.util.*;

@Service
@RequiredArgsConstructor
public class TaskPropertyService {
    private final TaskAccessGuard guard;
    private final EntitlementsService entitlements;
    private final JdbcTemplate jdbc;
    private final jakarta.persistence.EntityManager entityManager;
    private final TaskService tasks;
    public record Patch(List<String> add, List<String> remove) {}

    @Transactional
    public TaskResponse patch(String caller, String taskId, Patch patch) {
        var task=guard.loadTaskForCaller(caller,taskId,WorkspaceRole.ADMIN).task();
        var workspace=guard.loadActiveWorkspace(task.getWorkspaceId());
        entitlements.assertWriteAllowed(workspace.getProfileId());
        // Serialize deltas against assignment/field writes; never overwrite a selection read before this lock.
        jdbc.queryForList("SELECT id FROM \"Task\" WHERE id=? FOR UPDATE",String.class,taskId);
        entityManager.refresh(task);
        var catalog=jdbc.queryForList("SELECT unnest(task_property_catalog(?,?))",String.class,task.getProfileId(),task.getClientId());
        var add=patch.add()==null?List.<String>of():patch.add();
        var remove=patch.remove()==null?List.<String>of():patch.remove();
        if (add.size()+remove.size()>100 || !catalog.containsAll(add) || !catalog.containsAll(remove)) throw TaskProperties.unknown();
        var keys=new LinkedHashSet<>(TaskProperties.effective(task));
        keys.removeAll(remove); keys.addAll(add);
        jdbc.update(connection -> {
            var statement=connection.prepareStatement("UPDATE \"Task\" SET \"propertySet\"=?, \"propertySetOrigin\"='CUSTOM', version=version+1 WHERE id=?");
            statement.setArray(1,connection.createArrayOf("text",keys.toArray())); statement.setString(2,taskId); return statement;
        });
        entityManager.clear();
        return tasks.getTask(caller,taskId);
    }
}
