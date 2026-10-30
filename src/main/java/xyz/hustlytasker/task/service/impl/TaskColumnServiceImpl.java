package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.billing.service.EntitlementsService;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.dto.request.CreateTaskColumnRequest;
import xyz.hustlytasker.task.dto.request.SetTaskColumnValueRequest;
import xyz.hustlytasker.task.dto.request.UpdateTaskColumnRequest;
import xyz.hustlytasker.task.dto.response.TaskColumnsResponse;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskColumn;
import xyz.hustlytasker.task.entity.TaskColumnType;
import xyz.hustlytasker.task.entity.TaskColumnValue;
import xyz.hustlytasker.task.repository.TaskColumnRepository;
import xyz.hustlytasker.task.repository.TaskColumnValueRepository;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.task.service.TaskColumnService;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.math.BigDecimal;
import java.net.URI;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;

/**
 * VX-TASK-COLUMN-MENU-001. Two rules carry this class:
 *
 * <ul>
 *   <li><b>The type is fixed at creation.</b> Values are stored as text in a shape that belongs to the type, so a
 *       column that changed type would leave every stored value meaning something else.</li>
 *   <li><b>The service is the only writer of that shape.</b> Every value goes through {@link #normalise}, which either
 *       returns the canonical text or refuses — a number as digits, a date as {@code yyyy-MM-dd}, a checkbox as
 *       true/false, a select as one of its own options, a link as a full http(s) address.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskColumnServiceImpl implements TaskColumnService {

    /** A task list stays readable at about this width; the cap stops a runaway script, not a real project. */
    static final int MAX_COLUMNS_PER_PROJECT = 12;
    static final int MAX_OPTIONS = 20;
    private static final String ACTIVE_STATUS = "ACTIVE";

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final ProfileAccessService profileAccessService;
    private final EntitlementsService entitlementsService;
    private final ClientRepository clientRepository;
    private final TaskRepository taskRepository;
    private final TaskColumnRepository columnRepository;
    private final TaskColumnValueRepository valueRepository;
    private final xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository workspaceMemberRepository;
    // Start gate (V107): an editor's not-started task keeps its custom values to itself while the workspace requires Start.
    private final xyz.hustlytasker.task.util.StartGate startGate;

    @Override
    @Transactional(readOnly = true)
    public TaskColumnsResponse columns(String callerUserId, String workspaceId, Integer clientId) {
        // Reading is MEMBER+, like the task list these columns are drawn in.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        String profileId = profileIdOf(workspaceId);
        loadClient(clientId, profileId);
        List<TaskColumn> columns = columnRepository
                .findByProfileIdAndClientIdInOrderBySortOrderAscCreatedAtAsc(profileId, List.of(clientId));
        if (columns.isEmpty()) {
            return new TaskColumnsResponse(List.of(), List.of());
        }
        // Definitions are shared across the profile, but even an owner only receives values from this folder.
        // Editors additionally receive only their own tasks' values. Apply both restrictions in the database.
        boolean admin = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, workspaceId)
                .map(member -> TaskAccessGuard.isAdmin(member.getRole()))
                .orElse(false);
        List<TaskColumnValue> values = valueRepository.findVisibleValues(
                columns.stream().map(TaskColumn::getId).toList(), profileId, workspaceId, admin ? null : callerUserId);
        if (!admin && !values.isEmpty() && startGate != null) {
            // Start gate: the values of the caller's own tasks they have not started yet stay out (custom properties are
            // task content). Only editors' rows can be gated; the tasks are read once for the whole page.
            java.util.Set<String> locked = startGate.lockedIds(callerUserId, taskRepository.findAllById(
                    values.stream().map(TaskColumnValue::getTaskId).distinct().toList()));
            if (!locked.isEmpty()) {
                values = values.stream().filter(v -> !locked.contains(v.getTaskId())).toList();
            }
        }
        return new TaskColumnsResponse(
                columns.stream().map(TaskColumnServiceImpl::toView).toList(),
                values.stream()
                        .map(v -> new TaskColumnsResponse.ValueView(v.getColumnId(), v.getTaskId(), v.getValue()))
                        .toList());
    }

    @Override
    @Transactional
    public TaskColumnsResponse.ColumnView create(String callerUserId, String workspaceId, Integer clientId,
                                                 CreateTaskColumnRequest request) {
        String profileId = authorizeWrite(callerUserId, workspaceId);
        loadClient(clientId, profileId);
        if (columnRepository.countByProfileIdAndClientId(profileId, clientId) >= MAX_COLUMNS_PER_PROJECT) {
            throw new AppException(ErrorCode.TASK_COLUMN_LIMIT);
        }
        String name = request.name().trim();
        if (columnRepository.existsByClientIdAndNameIgnoreCase(clientId, name)) {
            throw new AppException(ErrorCode.TASK_COLUMN_NAME_TAKEN);
        }
        TaskColumn saved = columnRepository.save(TaskColumn.builder()
                .clientId(clientId)
                .profileId(profileId)
                .name(name)
                .type(request.type())
                .options(options(request.type(), request.options()))
                .sortOrder((int) columnRepository.countByProfileIdAndClientId(profileId, clientId))
                .createdById(callerUserId)
                .build());
        return toView(saved);
    }

    @Override
    @Transactional
    public TaskColumnsResponse.ColumnView update(String callerUserId, String workspaceId, String columnId,
                                                 UpdateTaskColumnRequest request) {
        String profileId = authorizeWrite(callerUserId, workspaceId);
        TaskColumn column = loadColumn(columnId, profileId);
        String name = request.name().trim();
        if (!name.equalsIgnoreCase(column.getName()) && columnRepository.existsByClientIdAndNameIgnoreCase(
                column.getClientId(), name)) {
            throw new AppException(ErrorCode.TASK_COLUMN_NAME_TAKEN);
        }
        column.setName(name);
        if (column.getType() == TaskColumnType.SELECT && request.options() != null) {
            // Dropping an option leaves the tasks that hold it alone: the value stays visible, and the next edit of
            // that cell has to pick from the new list. Deleting data because a list changed would be the worse answer.
            column.setOptions(options(TaskColumnType.SELECT, request.options()));
        }
        return toView(columnRepository.saveAndFlush(column));
    }

    @Override
    @Transactional
    public void delete(String callerUserId, String workspaceId, String columnId) {
        String profileId = authorizeWrite(callerUserId, workspaceId);
        TaskColumn column = loadColumn(columnId, profileId);
        // The values go with it through the DB's ON DELETE CASCADE.
        columnRepository.delete(column);
    }

    @Override
    @Transactional
    public void setValue(String callerUserId, String taskId, String columnId, SetTaskColumnValueRequest request) {
        Task task = taskRepository.findById(taskId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        // Editing a task's fields is an admin action everywhere else on this page; a custom field is no different.
        workspaceAccessService.verifyAccess(callerUserId, task.getWorkspaceId(), WorkspaceRole.ADMIN);
        String profileId = profileIdOf(task.getWorkspaceId());
        entitlementsService.assertWriteAllowed(profileId);
        TaskColumn column = loadColumn(columnId, profileId);
        requireColumnCoversTask(column, task, profileId);

        taskRepository.enableProperties(taskId, new String[]{"col:" + columnId});
        String raw = request.value() == null ? "" : request.value().trim();
        if (raw.isEmpty()) {
            valueRepository.findByColumnIdAndTaskId(columnId, taskId).ifPresent(valueRepository::delete);
            return;
        }
        String value = normalise(column, raw);
        TaskColumnValue row = valueRepository.findByColumnIdAndTaskId(columnId, taskId)
                .orElseGet(() -> TaskColumnValue.builder()
                        .columnId(columnId).taskId(taskId).profileId(profileId).build());
        row.setValue(value);
        row.setUpdatedById(callerUserId);
        valueRepository.save(row);
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /**
     * The column has to belong to the task's own project, or to the brand that project sits under — that second case
     * is the brand's list, which shows its campaigns' tasks and must be able to fill its own columns on them.
     */
    private void requireColumnCoversTask(TaskColumn column, Task task, String profileId) {
        if (task.getClientId() == null) {
            throw new AppException(ErrorCode.TASK_COLUMN_WRONG_PROJECT);
        }
        if (column.getClientId().equals(task.getClientId())) {
            return;
        }
        Integer parentId = clientRepository.findByIdAndProfileId(task.getClientId(), profileId)
                .map(Client::getParentId)
                .orElse(null);
        if (!column.getClientId().equals(parentId)) {
            throw new AppException(ErrorCode.TASK_COLUMN_WRONG_PROJECT);
        }
    }

    /** The canonical text for a value, or {@code 1409}. One place, so a cell can't store what a reader can't parse. */
    private static String normalise(TaskColumn column, String raw) {
        return switch (column.getType()) {
            case TEXT -> raw;
            case NUMBER -> {
                try {
                    yield new BigDecimal(raw).stripTrailingZeros().toPlainString();
                } catch (NumberFormatException e) {
                    throw new AppException(ErrorCode.TASK_COLUMN_VALUE_INVALID);
                }
            }
            case DATE -> {
                try {
                    yield LocalDate.parse(raw).toString();
                } catch (DateTimeParseException e) {
                    throw new AppException(ErrorCode.TASK_COLUMN_VALUE_INVALID);
                }
            }
            case LINK -> {
                if (!isHttpUrl(raw)) {
                    throw new AppException(ErrorCode.TASK_COLUMN_VALUE_INVALID);
                }
                yield raw;
            }
            case SELECT -> {
                List<String> options = column.getOptions() == null ? List.of() : column.getOptions();
                if (!options.contains(raw)) {
                    throw new AppException(ErrorCode.TASK_COLUMN_VALUE_INVALID);
                }
                yield raw;
            }
            case CHECKBOX -> {
                if (!"true".equalsIgnoreCase(raw) && !"false".equalsIgnoreCase(raw)) {
                    throw new AppException(ErrorCode.TASK_COLUMN_VALUE_INVALID);
                }
                yield raw.toLowerCase();
            }
        };
    }

    /** Same rule as a project link: a full http(s) address, which the project's own storage folders also are. */
    private static boolean isHttpUrl(String value) {
        try {
            URI uri = new URI(value);
            return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && !uri.getHost().isBlank();
        } catch (Exception e) {
            return false;
        }
    }

    /** SELECT keeps its choices (trimmed, no blanks, no duplicates); every other type has none at all. */
    private static List<String> options(TaskColumnType type, List<String> requested) {
        if (type != TaskColumnType.SELECT) {
            return null;
        }
        List<String> options = (requested == null ? List.<String>of() : requested).stream()
                .map(option -> option == null ? "" : option.trim())
                .filter(option -> !option.isEmpty())
                .distinct()
                .limit(MAX_OPTIONS)
                .toList();
        if (options.isEmpty()) {
            throw new AppException(ErrorCode.TASK_COLUMN_VALUE_INVALID);
        }
        return options;
    }

    private static TaskColumnsResponse.ColumnView toView(TaskColumn c) {
        return new TaskColumnsResponse.ColumnView(c.getId(), c.getClientId(), c.getName(), c.getType(),
                c.getOptions() == null ? List.of() : c.getOptions(), Objects.requireNonNullElse(c.getSortOrder(), 0));
    }

    /** Same IDOR order, profile-admin rule and plan write lock as every other project-level write (ClientLink). */
    private String authorizeWrite(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = profileIdOf(workspaceId);
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        entitlementsService.assertWriteAllowed(profileId);
        return profileId;
    }

    private String profileIdOf(String workspaceId) {
        return workspaceRepository.findById(workspaceId)
                .map(Workspace::getProfileId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
    }

    private Client loadClient(Integer clientId, String profileId) {
        Client client = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(client.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }
        return client;
    }

    private TaskColumn loadColumn(String columnId, String profileId) {
        return columnRepository.findByIdAndProfileId(columnId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.TASK_COLUMN_NOT_FOUND));
    }
}
