package xyz.hustlytasker.task;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.entity.Payroll;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItem;
import xyz.hustlytasker.payroll.entity.PayrollPeriodItemKind;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodItemRepository;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.payroll.repository.PayrollRepository;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;
import xyz.hustlytasker.portal.repository.ClientTaskRequestRepository;
import xyz.hustlytasker.review.service.TaskSyncService;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import xyz.hustlytasker.support.AbstractIntegrationTest;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §4.4) — the task flow on a real Postgres at V83, through the HTTP routes:
 * <ul>
 *   <li>every create path (single, batch, accepted client request, sample project) stamps the workspace's NEWEST OPEN period;
 *       a named period must be an OPEN one of the same workspace (1603/1604, nothing created); none open = no period;</li>
 *   <li>PATCH {@code payrollPeriodId} and {@code bulk/period}: OPEN → OPEN only, never cleared, OWNER/ADMIN only;</li>
 *   <li>the LOCKED guard (1197) on the status menu, the bulk bar, restore and the review page's Hoàn tất; CLOSED allows it;</li>
 *   <li>the list's {@code ?periodId=} filter (and {@code none}) with the period's name; Remove member's unpaid-pay warning;
 *       and Roll over is gone.</li>
 * </ul>
 */
class TaskPayrollPeriodIntegrationTest extends AbstractIntegrationTest {





    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired PayrollPeriodRepository payrollPeriodRepository;
    @Autowired PayrollPeriodItemRepository payrollPeriodItemRepository;
    @Autowired PayrollRepository payrollRepository;
    @Autowired ClientTaskRequestRepository clientTaskRequestRepository;
    @Autowired TaskSyncService taskSyncService;
    @Autowired java.time.Clock clock;

    // ============================================================== creation

    @Test
    void everyCreatePathStampsTheNewestOpenPeriod_lockedAndOlderOnesAreNotTheDefault() throws Exception {
        Team t = team("create");
        PayrollPeriod september = period(t, "September 2026", PayrollPeriodStatus.OPEN, 3);
        PayrollPeriod october = period(t, "October 2026", PayrollPeriodStatus.OPEN, 2);
        period(t, "November 2026", PayrollPeriodStatus.LOCKED, 1); // newer, but not open

        String single = json(send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/tasks"), Map.of("title", "Single"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.payrollPeriodId").value(october.getId())));
        assertEquals(october.getId(), task(JsonPath.read(single, "$.data.id")).getPayrollPeriodId());

        String batch = json(send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/tasks/batch"),
                Map.of("rows", List.of(Map.of("title", "Row 1"), Map.of("title", "Row 2"))))
                .andExpect(status().isOk()));
        List<String> batchIds = JsonPath.read(batch, "$.data.taskIds");
        assertEquals(2, batchIds.size());
        batchIds.forEach(id -> assertEquals(october.getId(), task(id).getPayrollPeriodId()));

        ClientTaskRequest request = clientTaskRequestRepository.save(ClientTaskRequest.builder().profileId(t.profile().getId())
                .workspaceId(t.id()).submittedVia("SHARE_LINK").title("From the client").status(ClientRequestStatus.NEW).build());
        String accepted = json(send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/client-requests/" + request.getId()
                + "/accept"), null).andExpect(status().isOk()));
        assertEquals(october.getId(), task(JsonPath.read(accepted, "$.data.taskId")).getPayrollPeriodId());

        // Creating the sample also writes its Brief; Profile ADMIN is no longer an implicit D1 grant.
        xyz.hustlytasker.support.TestAccess.grant(jdbcTemplate, t.id(), t.admin().getId(), "EDIT_BRIEF");
        String sample = json(send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/crm/sample-project"), null)
                .andExpect(status().isOk()));
        Integer projectId = JsonPath.read(sample, "$.data.projectId");
        List<Task> samples = taskRepository.findByWorkspaceId(t.id()).stream()
                .filter(x -> projectId.equals(x.getClientId())).toList();
        assertEquals(5, samples.size());
        samples.forEach(x -> assertEquals(october.getId(), x.getPayrollPeriodId(), x.getTitle()));

        // A named OPEN period wins over the default.
        send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/tasks"),
                Map.of("title", "Back-dated", "payrollPeriodId", september.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.payrollPeriodId").value(september.getId()));
    }

    /**
     * Round A2 (owner Q2, 2026-10-12): periods are created by hand only. A new workspace has NO period: its first task has none
     * ("Tasks without a period"), and the period list tells the web so (no period, defaultPeriodId null, the suggested name of a
     * first period = the current month) for its "Create your first period" prompt. Creating one by hand makes it the default.
     */
    @Test
    void aNewWorkspaceHasNoPeriod_itsFirstTaskHasNone_untilTheAdminCreatesOne() throws Exception {
        Team t = team("new_ws");
        String created = json(send(t.admin(), post("/api/v1/profiles/" + t.profile().getId() + "/workspaces"),
                Map.of("name", "Fresh " + UUID.randomUUID().toString().substring(0, 8))).andExpect(status().isOk()));
        String workspaceId = JsonPath.read(created, "$.data.id");

        assertEquals(0, payrollPeriodRepository.findByWorkspaceIdOrderByCreatedAtDescIdDesc(workspaceId).size(),
                "no automatic first period");

        String task = json(send(t.admin(), post("/api/v1/workspaces/" + workspaceId + "/tasks"), Map.of("title", "First"))
                .andExpect(status().isOk()));
        assertNull(JsonPath.read(task, "$.data.payrollPeriodId"));
        assertNull(task(JsonPath.read(task, "$.data.id")).getPayrollPeriodId());

        String periods = json(send(t.admin(), get("/api/v1/workspaces/" + workspaceId + "/payroll/periods"), null)
                .andExpect(status().isOk()));
        assertEquals(0, (int) JsonPath.read(periods, "$.data.periods.length()"));
        assertNull(JsonPath.read(periods, "$.data.defaultPeriodId"));
        String firstName = xyz.hustlytasker.payroll.util.PayrollPeriodNames.monthName(java.time.YearMonth.now(clock));
        assertEquals(firstName, JsonPath.read(periods, "$.data.suggestedName"));
        assertEquals(1, ((Number) JsonPath.read(periods, "$.data.tasksWithoutPeriodCount")).intValue());

        // The admin creates the first period by hand: it becomes the default of the next task (the first one stays without).
        String first = json(send(t.admin(), post("/api/v1/workspaces/" + workspaceId + "/payroll/periods"), Map.of())
                .andExpect(status().isOk()));
        assertEquals(firstName, JsonPath.read(first, "$.data.name"));
        String second = json(send(t.admin(), post("/api/v1/workspaces/" + workspaceId + "/tasks"), Map.of("title", "Second"))
                .andExpect(status().isOk()));
        assertEquals((String) JsonPath.read(first, "$.data.id"), JsonPath.read(second, "$.data.payrollPeriodId"));
    }

    @Test
    void aNamedPeriodMustBeAnOpenOneOfTheSameWorkspace_nothingIsCreatedOtherwise() throws Exception {
        Team t = team("create_refused");
        PayrollPeriod locked = period(t, "Locked", PayrollPeriodStatus.LOCKED, 2);
        PayrollPeriod closed = period(t, "Closed", PayrollPeriodStatus.CLOSED, 3);
        period(t, "Open", PayrollPeriodStatus.OPEN, 1);
        Team other = team("create_foreign");
        PayrollPeriod foreign = period(other, "Foreign", PayrollPeriodStatus.OPEN, 1);

        expectCode(send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/tasks"),
                Map.of("title", "x", "payrollPeriodId", locked.getId())), ErrorCode.PAYROLL_PERIOD_NOT_OPEN);
        expectCode(send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/tasks"),
                Map.of("title", "x", "payrollPeriodId", closed.getId())), ErrorCode.PAYROLL_PERIOD_NOT_OPEN);
        expectCode(send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/tasks"),
                Map.of("title", "x", "payrollPeriodId", foreign.getId())), ErrorCode.PAYROLL_PERIOD_NOT_FOUND);
        expectCode(send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/tasks/batch"),
                Map.of("rows", List.of(Map.of("title", "a"), Map.of("title", "b", "payrollPeriodId", foreign.getId())))),
                ErrorCode.PAYROLL_PERIOD_NOT_FOUND);
        assertEquals(0, taskRepository.findByWorkspaceId(t.id()).size(), "nothing created");

        // No OPEN period at all: the task is created without one ("Tasks without a period").
        Team bare = team("create_bare");
        period(bare, "Only locked", PayrollPeriodStatus.LOCKED, 1);
        String orphan = json(send(bare.admin(), post("/api/v1/workspaces/" + bare.id() + "/tasks"), Map.of("title", "Orphan"))
                .andExpect(status().isOk()));
        assertNull(task(JsonPath.read(orphan, "$.data.id")).getPayrollPeriodId());
    }

    // ============================================================== change (PATCH, bulk)

    @Test
    void patchMovesAnOpenTaskToAnOpenPeriod_neverOutOfOrIntoALockedOrClosedOne_neverCleared() throws Exception {
        Team t = team("patch");
        PayrollPeriod september = period(t, "September", PayrollPeriodStatus.OPEN, 4);
        PayrollPeriod october = period(t, "October", PayrollPeriodStatus.OPEN, 3);
        PayrollPeriod locked = period(t, "Locked", PayrollPeriodStatus.LOCKED, 2);
        PayrollPeriod closed = period(t, "Closed", PayrollPeriodStatus.CLOSED, 1);
        PayrollPeriod foreign = period(team("patch_foreign"), "Foreign", PayrollPeriodStatus.OPEN, 1);
        Task inSeptember = save(t, september, TaskStatusCatalog.COMPLETED, "100");
        Task inLocked = save(t, locked, TaskStatusCatalog.IN_PROGRESS, "100");

        send(t.admin(), patch("/api/v1/tasks/" + inSeptember.getId()), Map.of("payrollPeriodId", october.getId(), "version", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.payrollPeriodId").value(october.getId()))
                .andExpect(jsonPath("$.data.version").value(1));
        assertEquals(october.getId(), task(inSeptember.getId()).getPayrollPeriodId());

        expectCode(send(t.admin(), patch("/api/v1/tasks/" + inSeptember.getId()),
                Map.of("payrollPeriodId", locked.getId(), "version", 1)), ErrorCode.PAYROLL_PERIOD_NOT_OPEN);
        expectCode(send(t.admin(), patch("/api/v1/tasks/" + inSeptember.getId()),
                Map.of("payrollPeriodId", closed.getId(), "version", 1)), ErrorCode.PAYROLL_PERIOD_NOT_OPEN);
        expectCode(send(t.admin(), patch("/api/v1/tasks/" + inSeptember.getId()),
                Map.of("payrollPeriodId", foreign.getId(), "version", 1)), ErrorCode.PAYROLL_PERIOD_NOT_FOUND);
        expectCode(send(t.admin(), patch("/api/v1/tasks/" + inSeptember.getId()),
                Map.of("payrollPeriodId", "", "version", 1)), ErrorCode.BAD_REQUEST);
        expectCode(send(t.admin(), patch("/api/v1/tasks/" + inSeptember.getId()),
                Map.of("payrollPeriodId", september.getId(), "version", 0)), ErrorCode.TASK_VERSION_CONFLICT);
        // Out of a LOCKED period: the snapshot holds it.
        expectCode(send(t.admin(), patch("/api/v1/tasks/" + inLocked.getId()),
                Map.of("payrollPeriodId", october.getId(), "version", 0)), ErrorCode.PAYROLL_PERIOD_NOT_OPEN);
        // A form sent back with the same (LOCKED) period still saves its other fields.
        send(t.admin(), patch("/api/v1/tasks/" + inLocked.getId()),
                Map.of("payrollPeriodId", locked.getId(), "title", "Renamed", "version", 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.payrollPeriodId").value(locked.getId()));
        // Editors see the period, never change it.
        expectCode(send(t.editor(), patch("/api/v1/tasks/" + inSeptember.getId()),
                Map.of("payrollPeriodId", september.getId(), "version", 1)), ErrorCode.TASK_ACCESS_DENIED);

        Task after = task(inSeptember.getId());
        assertEquals(october.getId(), after.getPayrollPeriodId());
        assertEquals(1, after.getVersion());
        assertEquals(locked.getId(), task(inLocked.getId()).getPayrollPeriodId());
    }

    @Test
    void bulkPeriodMovesEachRowOnItsOwn_withAPerRowCode() throws Exception {
        Team t = team("bulk_period");
        PayrollPeriod september = period(t, "September", PayrollPeriodStatus.OPEN, 3);
        PayrollPeriod october = period(t, "October", PayrollPeriodStatus.OPEN, 2);
        PayrollPeriod locked = period(t, "Locked", PayrollPeriodStatus.LOCKED, 1);
        Task movable = save(t, september, TaskStatusCatalog.IN_PROGRESS, "1");
        Task orphan = save(t, null, TaskStatusCatalog.COMPLETED, "1");
        Task stuck = save(t, locked, TaskStatusCatalog.COMPLETED, "1");
        Task stale = save(t, september, TaskStatusCatalog.IN_PROGRESS, "1");
        Task elsewhere = save(team("bulk_period_other"), null, TaskStatusCatalog.IN_PROGRESS, "1");

        String body = json(send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/tasks/bulk/period"), Map.of(
                "payrollPeriodId", october.getId(),
                "items", List.of(item(movable, 0), item(orphan, 0), item(stuck, 0), item(stale, 7), item(elsewhere, 0))))
                .andExpect(status().isOk()));

        assertEquals(2, (int) JsonPath.read(body, "$.data.succeeded"));
        assertEquals(List.of(true, true, false, false, false), JsonPath.read(body, "$.data.results[*].ok"));
        assertEquals(List.of(ErrorCode.PAYROLL_PERIOD_NOT_OPEN.getCode(), ErrorCode.TASK_VERSION_CONFLICT.getCode(),
                ErrorCode.TASK_NOT_FOUND.getCode()), JsonPath.read(body, "$.data.results[2:].code"));
        assertEquals(october.getId(), task(movable.getId()).getPayrollPeriodId());
        assertEquals(october.getId(), task(orphan.getId()).getPayrollPeriodId(), "a task without a period gets one");
        assertEquals(locked.getId(), task(stuck.getId()).getPayrollPeriodId());
        assertEquals(september.getId(), task(stale.getId()).getPayrollPeriodId());

        // The target must be named; a member is refused before any row.
        expectCode(send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/tasks/bulk/period"),
                Map.of("items", List.of(item(movable, 1)))), ErrorCode.BAD_REQUEST);
        expectCode(send(t.editor(), post("/api/v1/workspaces/" + t.id() + "/tasks/bulk/period"),
                Map.of("payrollPeriodId", september.getId(), "items", List.of(item(movable, 1)))), ErrorCode.WORKSPACE_ACCESS_DENIED);
        assertEquals(october.getId(), task(movable.getId()).getPayrollPeriodId());
    }

    // ============================================================== LOCKED guard

    @Test
    void inALockedPeriodNoTaskEntersOrLeavesCompleted_isCancelledOrRestored_onEveryPath() throws Exception {
        Team t = team("locked_guard");
        PayrollPeriod locked = period(t, "Locked", PayrollPeriodStatus.LOCKED, 1);
        Task done = save(t, locked, TaskStatusCatalog.COMPLETED, "100");
        Task running = save(t, locked, TaskStatusCatalog.IN_PROGRESS, "100");
        Task cancelled = taskRepository.save(builder(t, locked, TaskStatusCatalog.CANCELLED, "1").isArchived(true).build());
        Task atA5 = taskRepository.save(builder(t, locked, TaskStatusCatalog.REVIEW_A5, "100").clientReview("APPROVED").build());

        // Reopen through the status menu.
        expectCode(send(t.admin(), patch("/api/v1/tasks/" + done.getId() + "/status"),
                Map.of("status", TaskStatusCatalog.IN_PROGRESS, "version", 0)), ErrorCode.PAYROLL_CYCLE_LOCKED);
        // Complete through the status menu.
        expectCode(send(t.admin(), patch("/api/v1/tasks/" + running.getId() + "/status"),
                Map.of("status", TaskStatusCatalog.COMPLETED, "version", 0)), ErrorCode.PAYROLL_CYCLE_LOCKED);
        // Cancel (= delete / archive) through the bulk bar: refused on the row.
        String bulk = json(send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/tasks/bulk/status"),
                Map.of("status", TaskStatusCatalog.CANCELLED, "items", List.of(item(running, 0))))
                .andExpect(status().isOk()));
        assertEquals(List.of(ErrorCode.PAYROLL_CYCLE_LOCKED.getCode()), JsonPath.read(bulk, "$.data.results[*].code"));
        // Restore a cancelled task.
        expectCode(send(t.admin(), post("/api/v1/tasks/" + cancelled.getId() + "/restore?version=0"), null),
                ErrorCode.PAYROLL_CYCLE_LOCKED);
        // The review page's Hoàn tất.
        AppException review = assertThrows(AppException.class,
                () -> taskSyncService.confirmTaskComplete(t.admin().getId(), atA5.getId()));
        assertEquals(ErrorCode.PAYROLL_CYCLE_LOCKED, review.getErrorCode());

        // Nothing moved; a move that leaves pay alone still goes through.
        assertEquals(TaskStatusCatalog.COMPLETED, task(done.getId()).getStatus());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, task(running.getId()).getStatus());
        assertEquals(TaskStatusCatalog.CANCELLED, task(cancelled.getId()).getStatus());
        assertEquals(TaskStatusCatalog.REVIEW_A5, task(atA5.getId()).getStatus());
        send(t.admin(), patch("/api/v1/tasks/" + running.getId() + "/status"),
                Map.of("status", TaskStatusCatalog.REVISION, "version", 0))
                .andExpect(status().isOk());
    }

    @Test
    void aClosedPeriodAllowsTheMove_q2A_andAnOpenOneToo() throws Exception {
        Team t = team("closed_guard");
        PayrollPeriod closed = period(t, "Closed", PayrollPeriodStatus.CLOSED, 2);
        PayrollPeriod open = period(t, "Open", PayrollPeriodStatus.OPEN, 1);
        Task doneInClosed = save(t, closed, TaskStatusCatalog.COMPLETED, "100");
        Task cancelledInClosed = taskRepository.save(builder(t, closed, TaskStatusCatalog.CANCELLED, "1").isArchived(true).build());
        Task runningInOpen = save(t, open, TaskStatusCatalog.IN_PROGRESS, "100");

        send(t.admin(), patch("/api/v1/tasks/" + doneInClosed.getId() + "/status"),
                Map.of("status", TaskStatusCatalog.IN_PROGRESS, "version", 0))
                .andExpect(status().isOk());
        send(t.admin(), post("/api/v1/tasks/" + cancelledInClosed.getId() + "/restore?version=0"), null)
                .andExpect(status().isOk());
        send(t.admin(), patch("/api/v1/tasks/" + runningInOpen.getId() + "/status"),
                Map.of("status", TaskStatusCatalog.COMPLETED, "version", 0))
                .andExpect(status().isOk());
        assertEquals(TaskStatusCatalog.COMPLETED, task(runningInOpen.getId()).getStatus());
    }

    // ============================================================== list filter

    @Test
    void theListFiltersByPeriodOrByNone_andNamesThePeriod() throws Exception {
        Team t = team("list");
        PayrollPeriod september = period(t, "September 2026", PayrollPeriodStatus.OPEN, 2);
        PayrollPeriod october = period(t, "October 2026", PayrollPeriodStatus.OPEN, 1);
        Task sep = save(t, september, TaskStatusCatalog.IN_PROGRESS, "1");
        Task oct = save(t, october, TaskStatusCatalog.IN_PROGRESS, "1");
        Task none = save(t, null, TaskStatusCatalog.IN_PROGRESS, "1");
        Task othersSep = taskRepository.save(builder(t, september, TaskStatusCatalog.IN_PROGRESS, "1").assigneeId(null)
                .status(TaskStatusCatalog.WAITING_FOR_ASSIGN).build());

        String all = list(t.admin(), t, "");
        assertEquals(4, ((List<?>) JsonPath.read(all, "$.data.content")).size());
        assertEquals(List.of("October 2026"), JsonPath.read(all, "$.data.content[?(@.id == '" + oct.getId() + "')].payrollPeriodName"));

        String bySep = list(t.admin(), t, "?periodId=" + september.getId());
        assertEquals(Set2.of(sep.getId(), othersSep.getId()), Set2.of(JsonPath.<List<String>>read(bySep, "$.data.content[*].id")));
        assertEquals(List.of("September 2026", "September 2026"), JsonPath.read(bySep, "$.data.content[*].payrollPeriodName"));

        String byNone = list(t.admin(), t, "?periodId=none");
        assertEquals(List.of(none.getId()), JsonPath.read(byNone, "$.data.content[*].id"));
        assertNull(task(none.getId()).getPayrollPeriodId());

        // An editor keeps the period filter on their own tasks.
        String editorSep = list(t.editor(), t, "?periodId=" + september.getId());
        assertEquals(List.of(sep.getId()), JsonPath.read(editorSep, "$.data.content[*].id"));
    }

    // ============================================================== remove member (H2), rollover

    @Test
    void removingAMemberWithUnpaidWorkWarnsButStillRemoves() throws Exception {
        Team t = team("unpaid");
        PayrollPeriod paid = period(t, "July", PayrollPeriodStatus.CLOSED, 4);
        PayrollPeriod lockedUnpaid = period(t, "August", PayrollPeriodStatus.LOCKED, 3);
        PayrollPeriod open = period(t, "September", PayrollPeriodStatus.OPEN, 2);
        Task julyTask = save(t, paid, TaskStatusCatalog.COMPLETED, "70");
        payrollPeriodItemRepository.save(item(t, paid, julyTask, "70"));
        payrollRepository.save(Payroll.builder().userId(t.editor().getId()).payrollPeriodId(paid.getId()).workspaceId(t.id())
                .profileId(t.profile().getId()).baseSalary(new BigDecimal("70")).bonus(BigDecimal.ZERO)
                .totalAmount(new BigDecimal("70")).status(Payroll.STATUS_PAID).paidAt(LocalDateTime.now()).build());
        Task augustTask = save(t, lockedUnpaid, TaskStatusCatalog.COMPLETED, "50");
        payrollPeriodItemRepository.save(item(t, lockedUnpaid, augustTask, "50"));
        save(t, open, TaskStatusCatalog.COMPLETED, "100");
        save(t, open, TaskStatusCatalog.IN_PROGRESS, "999"); // not done: not owed yet
        save(t, null, TaskStatusCatalog.COMPLETED, "5");
        // UX core-flow BE-FU (L3): the amounts follow the Salary page's rule — Profile ADMIN AND Money on the whole board. This
        // agency admin holds the Owner's per-person grant; without it see removingAMember_anAgencyAdminWithoutMoney….
        xyz.hustlytasker.support.TestAccess.grant(jdbcTemplate, t.id(), t.admin().getId(), "VIEW_MONEY");

        String warning = json(send(t.admin(), get("/api/v1/workspaces/" + t.id() + "/members/" + t.editor().getId()
                + "/unpaid-pay"), null).andExpect(status().isOk()));
        assertEquals(true, JsonPath.read(warning, "$.data.hasUnpaidPay"));
        assertEquals(3, (int) JsonPath.read(warning, "$.data.taskCount"));
        assertEquals(0, new BigDecimal(JsonPath.read(warning, "$.data.amountVnd").toString()).compareTo(new BigDecimal("155")));
        // Review fix (ka-final): sent as the payroll responses send money — no numeric(65,30) trailing zeros.
        assertTrue(warning.matches("(?s).*\"amountVnd\":155[,}].*"), warning);
        assertTrue(warning.matches("(?s).*\"amountVnd\":100[,}].*"), warning);
        assertEquals(List.of("September", "August"), JsonPath.read(warning, "$.data.periods[0:2].periodName"));
        assertEquals("NONE", JsonPath.read(warning, "$.data.periods[2].status"));

        String removed = json(send(t.admin(), delete("/api/v1/workspaces/" + t.id() + "/members/" + t.editor().getId()), null)
                .andExpect(status().isOk()));
        assertEquals(true, JsonPath.read(removed, "$.data.removed"));
        assertEquals(true, JsonPath.read(removed, "$.data.unpaidPay.hasUnpaidPay"));
        assertEquals(0, new BigDecimal(JsonPath.read(removed, "$.data.unpaidPay.amountVnd").toString())
                .compareTo(new BigDecimal("155")));
        assertFalse(workspaceMemberRepository.findByUserIdAndWorkspaceId(t.editor().getId(), t.id()).isPresent());

        // Someone with nothing owed: no warning. The pre-check needs a member (1117) and an ADMIN.
        User clean = member(t, "unpaid_clean", WorkspaceRole.MEMBER);
        send(t.admin(), get("/api/v1/workspaces/" + t.id() + "/members/" + clean.getId() + "/unpaid-pay"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasUnpaidPay").value(false))
                .andExpect(jsonPath("$.data.periods").isEmpty());
        expectCode(send(t.admin(), get("/api/v1/workspaces/" + t.id() + "/members/" + t.editor().getId() + "/unpaid-pay"),
                null), ErrorCode.WORKSPACE_MEMBER_NOT_FOUND);
        expectCode(send(clean, get("/api/v1/workspaces/" + t.id() + "/members/" + clean.getId() + "/unpaid-pay"), null),
                ErrorCode.WORKSPACE_ACCESS_DENIED);
    }

    /**
     * UX core-flow BE-FU (L3, the owner's "lock pay down hard"): an agency admin (Profile ADMIN) acting as the board's
     * Supervisor WITHOUT Money — refused the Salary page (1615) — gets the warning and the counts before removing a member,
     * never the amounts: not in the pre-check, not in the Remove response. Granted Money on the whole board, the same caller
     * reads them (removingAMemberWithUnpaidWorkWarnsButStillRemoves). Revoking the grant takes them away on the next request.
     */
    @Test
    void removingAMember_anAgencyAdminWithoutMoneyGetsCountsNotAmounts() throws Exception {
        Team t = team("unpaid_nomoney");
        PayrollPeriod open = period(t, "September", PayrollPeriodStatus.OPEN, 2);
        save(t, open, TaskStatusCatalog.COMPLETED, "100");
        save(t, open, TaskStatusCatalog.COMPLETED, "55");
        String url = "/api/v1/workspaces/" + t.id() + "/members/" + t.editor().getId() + "/unpaid-pay";

        String masked = json(send(t.admin(), get(url), null).andExpect(status().isOk()));
        assertEquals(true, JsonPath.read(masked, "$.data.hasUnpaidPay"));
        assertEquals(2, (int) JsonPath.read(masked, "$.data.taskCount"));
        assertNull(JsonPath.read(masked, "$.data.amountVnd"));
        List<Object> periodAmounts = JsonPath.read(masked, "$.data.periods[*].amountVnd");
        assertFalse(periodAmounts.isEmpty());
        assertTrue(periodAmounts.stream().allMatch(java.util.Objects::isNull), masked);

        // Granted, then revoked: read per request, so the amounts come and go with the grant.
        xyz.hustlytasker.support.TestAccess.grant(jdbcTemplate, t.id(), t.admin().getId(), "VIEW_MONEY");
        String full = json(send(t.admin(), get(url), null).andExpect(status().isOk()));
        assertEquals(0, new BigDecimal(JsonPath.read(full, "$.data.amountVnd").toString()).compareTo(new BigDecimal("155")));
        jdbcTemplate.update("DELETE FROM \"MemberAccessGrant\" WHERE \"workspaceId\" = ? AND \"userId\" = ? AND permission = ?",
                t.id(), t.admin().getId(), "VIEW_MONEY");

        String removed = json(send(t.admin(), delete("/api/v1/workspaces/" + t.id() + "/members/" + t.editor().getId()), null)
                .andExpect(status().isOk()));
        assertEquals(true, JsonPath.read(removed, "$.data.removed"));
        assertEquals(true, JsonPath.read(removed, "$.data.unpaidPay.hasUnpaidPay"));
        assertEquals(2, (int) JsonPath.read(removed, "$.data.unpaidPay.taskCount"));
        assertNull(JsonPath.read(removed, "$.data.unpaidPay.amountVnd"));
    }

    /**
     * Review fix (ka-final): a Completed task of a LOCKED period that its snapshot does not hold (a legacy snapshot cut at the
     * editor's payment, an editor set after the Lock) is still owed — the period's PAID row does not settle it (Close moves it
     * to an open period, where it is paid).
     */
    @Test
    void unpaidPayCountsACompletedTaskOutsideTheSnapshot_evenWhenThePeriodIsPaid() throws Exception {
        Team t = team("unpaid_late");
        PayrollPeriod locked = period(t, "September", PayrollPeriodStatus.LOCKED, 2);
        Task paidTask = save(t, locked, TaskStatusCatalog.COMPLETED, "100");
        payrollPeriodItemRepository.save(item(t, locked, paidTask, "100"));
        payrollRepository.save(Payroll.builder().userId(t.editor().getId()).payrollPeriodId(locked.getId()).workspaceId(t.id())
                .profileId(t.profile().getId()).baseSalary(new BigDecimal("100")).bonus(BigDecimal.ZERO)
                .totalAmount(new BigDecimal("100")).status(Payroll.STATUS_PAID).paidAt(LocalDateTime.now()).build());
        save(t, locked, TaskStatusCatalog.COMPLETED, "60"); // completed after the payment: outside the snapshot
        // L3 (BE-FU): the amounts need Money on the whole board as well — this agency admin holds it.
        xyz.hustlytasker.support.TestAccess.grant(jdbcTemplate, t.id(), t.admin().getId(), "VIEW_MONEY");

        String warning = json(send(t.admin(), get("/api/v1/workspaces/" + t.id() + "/members/" + t.editor().getId()
                + "/unpaid-pay"), null).andExpect(status().isOk()));
        assertEquals(true, JsonPath.read(warning, "$.data.hasUnpaidPay"));
        assertEquals(1, (int) JsonPath.read(warning, "$.data.taskCount"));
        assertEquals(0, new BigDecimal(JsonPath.read(warning, "$.data.amountVnd").toString()).compareTo(new BigDecimal("60")));
        assertEquals("September", JsonPath.read(warning, "$.data.periods[0].periodName"));
        assertEquals("LOCKED", JsonPath.read(warning, "$.data.periods[0].status"));
    }

    @Test
    void rollOverIsGone() throws Exception {
        Team t = team("rollover_gone");
        send(t.admin(), post("/api/v1/workspaces/" + t.id() + "/rollover"), null)
                .andExpect(status().is4xxClientError());
        assertEquals(1, workspaceRepository.findByProfileIdAndStatus(t.profile().getId(), WorkspaceStatus.ACTIVE).size());
    }

    // ============================================================== fixtures

    record Team(Profile profile, Workspace workspace, User admin, User editor) {
        String id() {
            return workspace.getId();
        }
    }

    private Team team(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = user(tag + "_admin");
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(admin.getId()).workspaceId(ws.getId())
                .role(WorkspaceRole.ADMIN).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(admin.getId()).profileId(profile.getId())
                .role(ProfileRole.ADMIN).build());
        Team team = new Team(profile, ws, admin, null);
        return new Team(profile, ws, admin, member(team, tag + "_editor", WorkspaceRole.MEMBER));
    }

    private User member(Team t, String tag, WorkspaceRole role) {
        User user = user(tag);
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(t.id()).role(role).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(t.profile().getId())
                .role(ProfileRole.USER).build());
        return user;
    }

    private User user(String tag) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com").displayName(name)
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
    }

    /** A period created {@code daysAgo} days ago — "newest" is the greatest createdAt. */
    private PayrollPeriod period(Team t, String name, PayrollPeriodStatus status, int daysAgo) {
        LocalDateTime now = LocalDateTime.now();
        PayrollPeriod period = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(t.id())
                .profileId(t.profile().getId()).name(name).status(status)
                .lockedAt(status.isLockedOrClosed() ? now : null)
                .closedAt(status == PayrollPeriodStatus.CLOSED ? now : null)
                .build());
        jdbcTemplate.update("UPDATE \"PayrollPeriod\" SET \"createdAt\" = ? WHERE id = ?", now.minusDays(daysAgo), period.getId());
        return period;
    }

    private Task.TaskBuilder builder(Team t, PayrollPeriod period, String status, String value) {
        return Task.builder().title("T_" + UUID.randomUUID()).workspaceId(t.id()).profileId(t.profile().getId())
                .payrollPeriodId(period == null ? null : period.getId()).assigneeId(t.editor().getId())
                .status(status).value(new BigDecimal(value)).wageVND(new BigDecimal(value))
                .isArchived(false).version(0);
    }

    private Task save(Team t, PayrollPeriod period, String status, String value) {
        return taskRepository.save(builder(t, period, status, value).build());
    }

    private Task task(String id) {
        return taskRepository.findById(id).orElseThrow();
    }

    private PayrollPeriodItem item(Team t, PayrollPeriod period, Task task, String value) {
        return PayrollPeriodItem.builder().workspaceId(t.id()).payrollPeriodId(period.getId()).kind(PayrollPeriodItemKind.TASK)
                .taskId(task.getId()).assigneeId(t.editor().getId()).valueVnd(new BigDecimal(value)).build();
    }

    private static Map<String, Object> item(Task task, int version) {
        return Map.of("taskId", task.getId(), "version", version);
    }

    private String list(User caller, Team t, String query) throws Exception {
        return json(send(caller, get("/api/v1/workspaces/" + t.id() + "/tasks" + query + (query.isEmpty() ? "?" : "&") + "size=50"),
                null).andExpect(status().isOk()));
    }

    private ResultActions send(User caller,
                               org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                               Object body) throws Exception {
        request.with(csrf()).header("Authorization", "Bearer "
                + jwtUtil.generateAccessToken(caller.getId(), caller.getRole().name(), caller.getSessionVersion()));
        if (body != null) {
            request.contentType("application/json").content(objectMapper.writeValueAsString(body));
        }
        return mockMvc.perform(request);
    }

    private static String json(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString();
    }

    private static void expectCode(ResultActions result, ErrorCode code) throws Exception {
        result.andExpect(status().is(code.getHttpStatus().value())).andExpect(jsonPath("$.code").value(code.getCode()));
    }

    /** Order-free comparison of id lists. */
    private static final class Set2 {
        static java.util.Set<String> of(String... ids) {
            return java.util.Set.of(ids);
        }

        static java.util.Set<String> of(List<String> ids) {
            assertTrue(ids.size() == new java.util.HashSet<>(ids).size(), "no duplicates: " + ids);
            return java.util.Set.copyOf(ids);
        }
    }
}
