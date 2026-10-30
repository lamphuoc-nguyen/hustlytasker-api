package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
import xyz.hustlytasker.task.dto.request.DuplicateTaskRequest;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.resource.TaskResourceService;
import xyz.hustlytasker.task.util.TaskManagerResolver;
import xyz.hustlytasker.task.util.TaskPayrollPeriods;
import xyz.hustlytasker.task.util.TaskProfitCalculator;
import xyz.hustlytasker.task.util.TaskDeadlines;
import xyz.hustlytasker.task.util.TaskProperties;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * "Duplicate task" — what a copy of a task carries, for {@code TaskServiceImpl.duplicateTask}. The copy is a NEW task made by
 * the one create path ({@code TaskServiceImpl.create}: plan write lock, client, Manager, project subfolder, payroll period and
 * assignee checks, fresh status from {@code TaskStatusCatalog}, audit, assignment notice); this class only says what that
 * create receives ({@link #prepare}), what it stamps on the row before the INSERT ({@link Copy#applyTo}) and what follows the
 * INSERT in the same transaction ({@link #copyInto}: tags, custom property values, resource items, the document's text).
 *
 * <p>Always carried: the project ({@code clientId}), its subfolder, the kind, the workspace. Never carried: status/stage,
 * review versions and outputs (a PARENT copy is created empty), comments, client feedback, notices, history, payroll
 * payments, invoice links, marketplace claim state, archived/cancelled, the Delivery folder ({@code fileLink}) and the
 * Frame.io login. A person who is no longer on the folder (D13 removed) is never carried.
 */
@Component
@RequiredArgsConstructor
class TaskDuplicator {

    /** The create limit of a title ({@code CreateTaskRequest.title}). */
    static final int TITLE_MAX = 500;
    static final String COPY_PREFIX = "Copy of ";

    private final JdbcTemplate db;
    private final TaskRepository taskRepository;
    private final TaskResourceService taskResources;
    private final TaskPayrollPeriods taskPayrollPeriods;
    private final TaskManagerResolver taskManagerResolver;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final Clock clock;

    /** The groups the caller ticked — {@link DuplicateTaskRequest.Include} with its defaults applied. */
    record Selection(boolean notes, boolean links, boolean files, boolean tags, boolean properties, boolean type,
                     boolean deadline, boolean manager, boolean assignee, boolean clientPrice, boolean editorPay,
                     boolean payrollPeriod, boolean document) {

        static Selection of(DuplicateTaskRequest.Include i) {
            if (i == null) {
                i = new DuplicateTaskRequest.Include();
            }
            return new Selection(on(i.getNotes()), on(i.getLinks()), on(i.getFiles()), on(i.getTags()),
                    on(i.getProperties()), on(i.getType()), on(i.getDeadline()), on(i.getManager()),
                    Boolean.TRUE.equals(i.getAssignee()), on(i.getClientPrice()), on(i.getEditorPay()),
                    on(i.getPayrollPeriod()), on(i.getDocument()));
        }

        private static boolean on(Boolean flag) {
            return flag == null || flag;
        }
    }

    /**
     * One planned copy: the source, the selection and the create request built from them. {@link #carriesMoney} — the copy
     * writes a price or a pay (a non-zero figure of a ticked money group), which asks for the caller's Money over the project.
     */
    record Copy(Task source, Selection selection, CreateTaskRequest request) {

        boolean carriesMoney() {
            return (selection.clientPrice() && clientMoney(source)) || (selection.editorPay() && editorMoney(source));
        }

        /**
         * Before the INSERT: the stored figures of the ticked money groups exactly as the source holds them (never converted
         * again at today's rate), and the packed link columns. The profit follows the figures the copy ends up with.
         */
        void applyTo(Task task) {
            if (selection.clientPrice()) {
                task.setClientCurrency(source.getClientCurrency());
                task.setClientPrice(source.getClientPrice());
                task.setJobPriceUSD(source.getJobPriceUSD() != null ? source.getJobPriceUSD() : BigDecimal.ZERO);
                if (source.getExchangeRate() != null) {
                    task.setExchangeRate(source.getExchangeRate());
                }
            }
            if (selection.editorPay()) {
                task.setEditorCurrency(source.getEditorCurrency());
                task.setEditorAmount(source.getEditorAmount());
                task.setWageVND(source.getWageVND() != null ? source.getWageVND() : BigDecimal.ZERO);
                task.setValue(source.getValue() != null ? source.getValue() : BigDecimal.ZERO);
            }
            task.setProfitVND(TaskProfitCalculator.calculate(task.getJobPriceUSD(), task.getExchangeRate(),
                    task.getWageVND(), task.getValue()));
            if (selection.links()) {
                task.setReferences(source.getReferences());
                task.setResources(source.getResources());
                task.setCollectFilesLink(source.getCollectFilesLink());
                task.setSubmissionFolder(source.getSubmissionFolder());
            }
        }

        private static boolean clientMoney(Task t) {
            return nonZero(t.getClientPrice()) || nonZero(t.getJobPriceUSD());
        }

        private static boolean editorMoney(Task t) {
            return nonZero(t.getEditorAmount()) || nonZero(t.getWageVND()) || nonZero(t.getValue());
        }

        private static boolean nonZero(BigDecimal amount) {
            return amount != null && amount.signum() != 0;
        }
    }

    /**
     * The copy of {@code source} the request asks for. Called after the caller passed the create's access check; the create
     * itself then runs every check of a plain create on the request built here.
     *
     * <ul>
     *   <li>Manager: the source's when ticked AND they may still be one (an active OWNER/ADMIN of the folder); otherwise none
     *       is named and the create's own default applies (the creator, [ADD-11] a) — a removed Manager is never copied.</li>
     *   <li>Assignee: the source's when ticked and still on the folder; the create's gates (availability…) then decide,
     *       refusing the whole copy with their error.</li>
     *   <li>Payroll period: the source's when ticked and still OPEN; otherwise none is named and the create's default applies
     *       (the newest OPEN period, or none).</li>
     * </ul>
     */
    Copy prepare(Task source, DuplicateTaskRequest request) {
        Selection s = Selection.of(request == null ? null : request.getInclude());
        String workspaceId = source.getWorkspaceId();

        String managerId = s.manager() && source.getManagerId() != null
                && taskManagerResolver.canBeManager(source.getManagerId(), workspaceId) ? source.getManagerId() : null;
        String assigneeId = s.assignee() && source.getAssigneeId() != null
                && workspaceMemberRepository.existsByUserIdAndWorkspaceId(source.getAssigneeId(), workspaceId)
                ? source.getAssigneeId() : null;
        String periodId = s.payrollPeriod() && source.getPayrollPeriodId() != null
                && taskPayrollPeriods.openOrReason(source.getPayrollPeriodId(), workspaceId) == null
                ? source.getPayrollPeriodId() : null;

        CreateTaskRequest create = CreateTaskRequest.builder()
                .title(title(source, request == null ? null : request.getTitle()))
                .clientId(source.getClientId())
                .projectFolderId(source.getProjectFolderId())
                .kind(source.getKind())
                .type(s.type() ? source.getType() : null)
                // V108: all three deadline fields — the moment (ISO-8601, Z), all-day or not, and the zone it was set in — so
                // the copy is due at the same moment and shows the same date / time to everyone.
                .deadline(s.deadline() && source.getDeadline() != null
                        ? TaskDeadlines.instant(source.getDeadline()).toString() : null)
                .deadlineAllDay(s.deadline() && source.getDeadline() != null ? Boolean.TRUE.equals(source.getDeadlineAllDay()) : null)
                .deadlineTimeZone(s.deadline() && source.getDeadline() != null
                        ? TaskDeadlines.Value.of(source).timeZone() : null)
                .notesEn(s.notes() ? source.getNotesEn() : null)
                .notesVi(s.notes() ? source.getNotesVi() : null)
                .managerId(managerId)
                .assigneeId(assigneeId)
                .payrollPeriodId(periodId)
                .propertySet(s.properties() ? propertySelection(source) : null)
                .build();
        return new Copy(source, s, create);
    }

    /** The title asked for (trimmed), else "Copy of " + the source's, cut to the create limit. */
    static String title(Task source, String requested) {
        if (requested != null && !requested.isBlank()) {
            return requested.trim();
        }
        String copy = COPY_PREFIX + (source.getTitle() == null ? "" : source.getTitle().trim());
        return copy.length() <= TITLE_MAX ? copy : copy.substring(0, TITLE_MAX).trim();
    }

    /**
     * The source's shown properties, as a create selection: FULL and MINIMAL stay presets (resolved against today's catalog,
     * as a create does), a custom or legacy set becomes the same list minus any key the project's catalog no longer has (a
     * deleted custom column), so the copy is never refused over it.
     */
    private Object propertySelection(Task source) {
        String origin = source.getPropertySetOrigin();
        if ("FULL".equals(origin) || "MINIMAL".equals(origin)) {
            return origin;
        }
        List<String> catalog = TaskProperties.catalog(taskRepository.propertyCatalog(source.getProfileId(), source.getClientId()));
        return TaskProperties.effective(source).stream().filter(catalog::contains).toList();
    }

    /**
     * After the INSERT, in the create's transaction: the ticked side tables of the source onto {@code copy}. Tags and custom
     * property values are the source's rows (same project, so every column still covers the copy); resource items are
     * references to the SAME stored files / library items ({@link TaskResourceService#copyCreated}) — nothing is uploaded
     * or duplicated in storage; a DOCUMENT's current text becomes the copy's first saved text (no revision history).
     */
    void copyInto(String callerUserId, Copy plan, Task copy) {
        Selection s = plan.selection();
        Task source = plan.source();
        if (s.tags()) {
            // TaskTag has no tenant column: the tag's own workspace must be the task's (TaskTableFieldsService.tags).
            int tags = db.update("INSERT INTO \"TaskTag\" (id,\"taskId\",\"tagCategoryId\") "
                            + "SELECT gen_random_uuid()::text, ?, t.\"tagCategoryId\" FROM \"TaskTag\" t "
                            + "JOIN \"TagCategory\" c ON c.id = t.\"tagCategoryId\" "
                            + "WHERE t.\"taskId\" = ? AND c.\"workspaceId\" = ? "
                            + "ON CONFLICT (\"taskId\",\"tagCategoryId\") DO NOTHING",
                    copy.getId(), source.getId(), copy.getWorkspaceId());
            if (tags > 0) {
                taskRepository.enableProperties(copy.getId(), new String[]{"TAGS"});
            }
        }
        if (s.properties() && source.getProfileId() != null) {
            db.update("INSERT INTO \"TaskColumnValue\" (id,\"columnId\",\"taskId\",\"profileId\",value,\"updatedById\",\"updatedAt\") "
                            + "SELECT gen_random_uuid()::text, v.\"columnId\", ?, v.\"profileId\", v.value, ?, ? "
                            + "FROM \"TaskColumnValue\" v WHERE v.\"taskId\" = ? AND v.\"profileId\" = ?",
                    copy.getId(), callerUserId, LocalDateTime.now(clock), source.getId(), source.getProfileId());
        }
        taskResources.copyCreated(callerUserId, source, copy, s.links(), s.files());
        if (s.document() && source.getKind() == TaskKind.DOCUMENT && source.getDocument() != null
                && !source.getDocument().isBlank()) {
            taskRepository.casSaveDocument(copy.getId(), 0, source.getDocument(), callerUserId, LocalDateTime.now(clock));
        }
    }
}
