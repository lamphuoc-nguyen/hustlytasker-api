package xyz.hustlytasker.task;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.billing.config.BillingProperties;
import xyz.hustlytasker.billing.entity.BillingInterval;
import xyz.hustlytasker.billing.entity.PlanCode;
import xyz.hustlytasker.billing.entity.PlanSubscription;
import xyz.hustlytasker.billing.entity.PlanSubscriptionMember;
import xyz.hustlytasker.billing.entity.SubscriptionStatus;
import xyz.hustlytasker.billing.repository.PlanSubscriptionMemberRepository;
import xyz.hustlytasker.billing.repository.PlanSubscriptionRepository;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.payroll.entity.MonthlyRank;
import xyz.hustlytasker.payroll.repository.MonthlyRankRepository;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AF Giai đoạn F (OPEN_ITEMS N48 (3), D-AF-6 + D-AF-21…25) — ba route {@code POST /api/v1/workspaces/{ws}/tasks/bulk/*}.
 *
 * <p>Hợp đồng ghim ở đây: (1) bước chặn cả request (role, khoá gói, số item, id trùng) chạy TRƯỚC vòng và không ghi gì; (2) id không
 * thuộc workspace đường dẫn nhận dòng 1125 y hệt id bịa, kể cả khi caller cũng là ADMIN ở workspace của task đó — đường lẻ sẽ cho qua;
 * (3) mỗi id đi đúng đường lẻ trong transaction riêng, nên một dòng hỏng không kéo các dòng khác theo; (4) "xoá hàng loạt" là huỷ.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc
@Testcontainers
class TaskBulkIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
    }

    @MockitoBean
    JavaMailSender javaMailSender;

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired MonthlyRankRepository monthlyRankRepository;
    @Autowired xyz.hustlytasker.payroll.repository.PayrollPeriodRepository payrollPeriodRepository;
    @Autowired NotificationRepository notificationRepository;
    @Autowired BillingProperties billingProperties;
    @Autowired PlanSubscriptionRepository subscriptionRepository;
    @Autowired PlanSubscriptionMemberRepository subscriptionMemberRepository;

    private static final String ENFORCED_SINCE = "2000-01-01T00:00:00";

    // ---------------------------------------------------------------------------------------------------------------
    // Chặn cả request
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void everyBulkRouteRejectsAMemberAndAnOutsiderBeforeTouchingAnything() throws Exception {
        Ws ws = newWorkspace("bulk_role");
        User member = newMember(ws, "bulk_role_member", WorkspaceRole.MEMBER);
        User outsider = newUser("bulk_role_outsider", UserRole.USER);
        Task task = newTask(ws, TaskStatusCatalog.IN_PROGRESS, member.getId());

        for (User caller : List.of(member, outsider)) {
            for (Map.Entry<String, Map<String, Object>> route : routes(List.of(item(task, 0)), member.getId()).entrySet()) {
                bulk(caller, ws, route.getKey(), route.getValue())
                        .andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.code").value(ErrorCode.WORKSPACE_ACCESS_DENIED.getCode()));
            }
        }
        Task after = reload(task);
        assertEquals(0, after.getVersion(), "không route nào được ghi khi caller không phải ADMIN");
    }

    @Test
    void itemsMustBeOneToTwoHundredDistinctTaskIds() throws Exception {
        Ws ws = newWorkspace("bulk_items");
        Task task = newTask(ws, TaskStatusCatalog.IN_PROGRESS, null);

        bulk(ws.admin(), ws, "status", statusBody(List.of(), TaskStatusCatalog.CANCELLED))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        List<Map<String, Object>> tooMany = new ArrayList<>();
        for (int i = 0; i < 201; i++) {
            tooMany.add(Map.of("taskId", UUID.randomUUID().toString(), "version", 0));
        }
        bulk(ws.admin(), ws, "status", statusBody(tooMany, TaskStatusCatalog.CANCELLED))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        bulk(ws.admin(), ws, "status", statusBody(List.of(item(task, 0), item(task, 0)), TaskStatusCatalog.CANCELLED))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));

        assertEquals(0, reload(task).getVersion(), "id trùng phải bị chặn trước vòng — không dòng nào được ghi");
    }

    @Test
    void anUnknownStatusRejectsTheWholeRequest() throws Exception {
        Ws ws = newWorkspace("bulk_badstatus");
        Task task = newTask(ws, TaskStatusCatalog.IN_PROGRESS, null);

        bulk(ws.admin(), ws, "status", statusBody(List.of(item(task, 0)), "HIDDEN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.TASK_INVALID_STATUS.getCode()));
        assertEquals(0, reload(task).getVersion());
    }

    @Test
    void theThirtyFirstBulkRequestInAMinuteIsRateLimited() throws Exception {
        Ws ws = newWorkspace("bulk_rate");
        List<Map<String, Object>> invented = List.of(Map.of("taskId", UUID.randomUUID().toString(), "version", 0));
        for (int i = 0; i < 30; i++) {
            bulk(ws.admin(), ws, "status", statusBody(invented, TaskStatusCatalog.CANCELLED)).andExpect(status().isOk());
        }
        bulk(ws.admin(), ws, "status", statusBody(invented, TaskStatusCatalog.CANCELLED))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(ErrorCode.TOO_MANY_REQUESTS.getCode()));
    }

    @Test
    void aGracedWorkspaceRejectsEveryBulkRouteWholeAndWritesNothing() throws Exception {
        Ws ws = newWorkspace("bulk_grace");
        User editor = newMember(ws, "bulk_grace_editor", WorkspaceRole.MEMBER);
        Task task = newTask(ws, TaskStatusCatalog.IN_PROGRESS, null);
        seedSubscription(ws.profile(), PlanCode.AGENCY, SubscriptionStatus.EXPIRED, LocalDateTime.now().minusDays(1));

        String original = billingProperties.getEnforcementStart();
        billingProperties.setEnforcementStart(ENFORCED_SINCE);
        try {
            for (Map.Entry<String, Map<String, Object>> route : routes(List.of(item(task, 0)), editor.getId()).entrySet()) {
                // Không phải 200 kèm từng dòng 1270: FE sẽ đọc thành "thành công một phần" (D-AF-22).
                bulk(ws.admin(), ws, route.getKey(), route.getValue())
                        .andExpect(status().is(ErrorCode.BILLING_READ_ONLY.getHttpStatus().value()))
                        .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_READ_ONLY.getCode()));
            }
        } finally {
            billingProperties.setEnforcementStart(original);
        }
        assertEquals(0, reload(task).getVersion());
    }

    @Test
    void aLockedWorkspaceRejectsEveryBulkRoute() throws Exception {
        Ws ws = newWorkspace("bulk_locked");
        User editor = newMember(ws, "bulk_locked_editor", WorkspaceRole.MEMBER);
        Task task = newTask(ws, TaskStatusCatalog.IN_PROGRESS, null);

        String original = billingProperties.getEnforcementStart();
        billingProperties.setEnforcementStart(ENFORCED_SINCE);
        try {
            for (Map.Entry<String, Map<String, Object>> route : routes(List.of(item(task, 0)), editor.getId()).entrySet()) {
                bulk(ws.admin(), ws, route.getKey(), route.getValue())
                        .andExpect(status().is(ErrorCode.BILLING_LOCKED.getHttpStatus().value()))
                        .andExpect(jsonPath("$.code").value(ErrorCode.BILLING_LOCKED.getCode()));
            }
        } finally {
            billingProperties.setEnforcementStart(original);
        }
        assertEquals(0, reload(task).getVersion());
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Từng dòng
    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void aTaskFromAnotherWorkspaceOrAnInventedIdFailsItsRowIdenticallyWhileTheRestIsWritten() throws Exception {
        Ws a = newWorkspace("bulk_idor_a");
        // Caller là ADMIN ở CẢ HAI workspace — đúng ca đường lẻ tự cho qua, chỉ bước lọc theo workspace đường dẫn chặn được.
        Workspace bWorkspace = workspaceRepository.save(Workspace.builder().name("bulk_idor_b_" + UUID.randomUUID())
                .profileId(a.profile().getId()).status(WorkspaceStatus.ACTIVE).build());
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(a.admin().getId()).workspaceId(bWorkspace.getId()).role(WorkspaceRole.ADMIN).build());
        Ws b = new Ws(a.profile(), bWorkspace, a.admin());

        Task a1 = newTask(a, TaskStatusCatalog.IN_PROGRESS, null);
        Task a2 = newTask(a, TaskStatusCatalog.IN_PROGRESS, null);
        Task foreign = newTask(b, TaskStatusCatalog.IN_PROGRESS, null);
        List<Map<String, Object>> items = List.of(item(a1, 0), item(foreign, 0),
                Map.of("taskId", UUID.randomUUID().toString(), "version", 0), item(a2, 0));

        String body = bulk(a.admin(), a, "status", statusBody(items, TaskStatusCatalog.CANCELLED))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requested").value(4))
                .andExpect(jsonPath("$.data.succeeded").value(2))
                .andExpect(jsonPath("$.data.failed").value(2))
                .andExpect(jsonPath("$.data.results[0].taskId").value(a1.getId()))
                .andExpect(jsonPath("$.data.results[0].ok").value(true))
                .andExpect(jsonPath("$.data.results[0].version").value(1))
                .andExpect(jsonPath("$.data.results[1].ok").value(false))
                .andExpect(jsonPath("$.data.results[1].code").value(ErrorCode.TASK_NOT_FOUND.getCode()))
                .andExpect(jsonPath("$.data.results[2].code").value(ErrorCode.TASK_NOT_FOUND.getCode()))
                .andExpect(jsonPath("$.data.results[3].ok").value(true))
                .andReturn().getResponse().getContentAsString();

        String foreignMessage = JsonPath.read(body, "$.data.results[1].message");
        String inventedMessage = JsonPath.read(body, "$.data.results[2].message");
        assertEquals(inventedMessage, foreignMessage, "task thật của workspace khác và id bịa phải không phân biệt được");

        Task foreignAfter = reload(foreign);
        assertEquals(TaskStatusCatalog.IN_PROGRESS, foreignAfter.getStatus());
        assertEquals(0, foreignAfter.getVersion());
        assertEquals(TaskStatusCatalog.CANCELLED, reload(a1).getStatus());
        assertEquals(TaskStatusCatalog.CANCELLED, reload(a2).getStatus());
    }

    @Test
    void aStaleVersionFailsOnlyItsOwnRowAndTheOthersAreCommitted() throws Exception {
        Ws ws = newWorkspace("bulk_stale");
        Task t1 = newTask(ws, TaskStatusCatalog.IN_PROGRESS, null);
        Task t2 = newTask(ws, TaskStatusCatalog.IN_PROGRESS, null);
        Task t3 = newTask(ws, TaskStatusCatalog.IN_PROGRESS, null);

        bulk(ws.admin(), ws, "status", statusBody(List.of(item(t1, 0), item(t2, 7), item(t3, 0)), TaskStatusCatalog.CANCELLED))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(2))
                .andExpect(jsonPath("$.data.results[1].code").value(ErrorCode.TASK_VERSION_CONFLICT.getCode()));

        assertEquals(TaskStatusCatalog.CANCELLED, reload(t1).getStatus());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(t2).getStatus());
        assertEquals(TaskStatusCatalog.CANCELLED, reload(t3).getStatus(),
                "dòng SAU dòng hỏng cũng phải commit — một transaction chung sẽ rollback cả lô");
    }

    @Test
    void cancellingInBulkIsTheBulkDeleteAndEachTaskCanStillBeRestored() throws Exception {
        Ws ws = newWorkspace("bulk_cancel");
        User editor = newMember(ws, "bulk_cancel_editor", WorkspaceRole.MEMBER);
        Task t1 = newTask(ws, TaskStatusCatalog.ASSIGNED, editor.getId());
        Task t2 = newTask(ws, TaskStatusCatalog.WAITING_FOR_ASSIGN, null);

        bulk(ws.admin(), ws, "status", statusBody(List.of(item(t1, 0), item(t2, 0)), TaskStatusCatalog.CANCELLED))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(2));

        assertTrue(reload(t1).getIsArchived());
        assertTrue(reload(t2).getIsArchived());
        assertEquals(2, taskRepository.findByWorkspaceIdAndStatusIn(ws.id(), TaskStatusCatalog.CANCELLED_ANY,
                org.springframework.data.domain.PageRequest.of(0, 10)).getTotalElements(), "cả hai hiện ở màn task đã huỷ");

        mockMvc.perform(post("/api/v1/tasks/" + t1.getId() + "/restore").with(csrf())
                        .header("Authorization", bearer(ws.admin())).param("version", "1"))
                .andExpect(status().isOk());
        Task restored = reload(t1);
        assertFalse(restored.getIsArchived());
        assertEquals(TaskStatusCatalog.ASSIGNED, restored.getStatus());
    }

    /**
     * Spec v2 §10 "admins move freely" (W4): the product link is the EDITOR's submission (In progress → Revision); the bulk
     * bar is admin-only, so an admin's bulk move into Revision needs no link. Replaces the old "row without a link fails"
     * assertion; the editor's refusal is pinned in TaskManualMoveServiceTest / TaskDeliveryTest.
     */
    @Test
    void movingToRevisionInBulkNeedsNoProductLink_adminMovesFreely() throws Exception {
        Ws ws = newWorkspace("bulk_revision");
        // R4 (W1-B): the tasks have an editor — an unassigned task cannot be moved to a working status at all.
        User editor = newMember(ws, "bulk_revision_editor", WorkspaceRole.MEMBER);
        LocalDateTime deadline = LocalDateTime.of(2026, 10, 25, 18, 0);
        Task noLink = newTask(ws, TaskStatusCatalog.IN_PROGRESS, editor.getId());
        Task withLink = taskRepository.save(taskBuilder(ws, TaskStatusCatalog.IN_PROGRESS, editor.getId())
                .productLink("https://p.example").deadline(deadline).build());

        bulk(ws.admin(), ws, "status", statusBody(List.of(item(noLink, 0), item(withLink, 0)), TaskStatusCatalog.REVISION))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(2))
                .andExpect(jsonPath("$.data.results[0].ok").value(true))
                .andExpect(jsonPath("$.data.results[1].ok").value(true));
        assertEquals(TaskStatusCatalog.REVISION, reload(noLink).getStatus());
        Task revised = reload(withLink);
        assertEquals(TaskStatusCatalog.REVISION, revised.getStatus());
        // Spec v2 R3' (replaces D2/RV 2026-09-10): a bulk move to Revision keeps the deadline.
        assertEquals(deadline, revised.getDeadline());
    }

    /** Spec v2 R4: a bulk move of an unassigned task into a working status fails that row only (assign first). */
    @Test
    void movingAnUnassignedTaskToAWorkingStatusFailsThatRowOnly_R4() throws Exception {
        Ws ws = newWorkspace("bulk_r4");
        User editor = newMember(ws, "bulk_r4_editor", WorkspaceRole.MEMBER);
        Task queued = newTask(ws, TaskStatusCatalog.WAITING_FOR_ASSIGN, null);
        Task assigned = newTask(ws, TaskStatusCatalog.ASSIGNED, editor.getId());

        bulk(ws.admin(), ws, "status", statusBody(List.of(item(queued, 0), item(assigned, 0)), TaskStatusCatalog.IN_PROGRESS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.results[0].code").value(ErrorCode.TASK_ASSIGNEE_REQUIRED.getCode()))
                .andExpect(jsonPath("$.data.results[1].ok").value(true));
        Task stillQueued = reload(queued);
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, stillQueued.getStatus());
        assertNull(stillQueued.getAssigneeId());
        assertEquals(TaskStatusCatalog.IN_PROGRESS, reload(assigned).getStatus());
    }

    @Test
    void bulkAssignRunsTheSingleAssignPathForEveryTask() throws Exception {
        Ws ws = newWorkspace("bulk_assign");
        User editor = newMember(ws, "bulk_assign_editor", WorkspaceRole.MEMBER);
        User rankD = newMember(ws, "bulk_assign_rankd", WorkspaceRole.MEMBER);
        // Payroll period round A: the rank of the workspace's newest LOCKED/CLOSED period is the one the guard reads.
        xyz.hustlytasker.payroll.entity.PayrollPeriod graded = payrollPeriodRepository.save(
                xyz.hustlytasker.payroll.entity.PayrollPeriod.builder().workspaceId(ws.id()).profileId(ws.profile().getId())
                        .name("August 2026").status(xyz.hustlytasker.payroll.entity.PayrollPeriodStatus.LOCKED)
                        .lockedAt(LocalDateTime.now()).build());
        monthlyRankRepository.save(MonthlyRank.builder().userId(rankD.getId()).payrollPeriodId(graded.getId())
                .workspaceId(ws.id()).profileId(ws.profile().getId())
                .totalTasks(1).totalPenalty(3).errorRate(1d).rank("D").build());
        User stranger = newUser("bulk_assign_stranger", UserRole.USER);
        LocalDateTime deadline = LocalDateTime.of(2026, 10, 25, 18, 0);
        Task t1 = taskRepository.save(taskBuilder(ws, TaskStatusCatalog.WAITING_FOR_ASSIGN, null).deadline(deadline).build());
        Task t2 = newTask(ws, TaskStatusCatalog.WAITING_FOR_ASSIGN, null);
        Task t3 = newTask(ws, TaskStatusCatalog.WAITING_FOR_ASSIGN, null);

        bulk(ws.admin(), ws, "assign", assignBody(List.of(item(t1, 0), item(t2, 0)), editor.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(2));
        for (Task t : List.of(t1, t2)) {
            Task after = reload(t);
            assertEquals(editor.getId(), after.getAssigneeId());
            assertEquals(TaskStatusCatalog.ASSIGNED, after.getStatus());
            assertTrue(notificationRepository.existsByUserIdAndTaskIdAndType(editor.getId(), t.getId(), NotificationType.TASK_ASSIGNED),
                    "mỗi task giao trong lô có thông báo riêng như đường lẻ");
        }

        bulk(ws.admin(), ws, "assign", assignBody(List.of(item(t3, 0)), rankD.getId()))
                .andExpect(jsonPath("$.data.results[0].code").value(ErrorCode.TASK_ASSIGNEE_RANK_BLOCKED.getCode()));
        bulk(ws.admin(), ws, "assign", assignBody(List.of(item(t3, 0)), stranger.getId()))
                .andExpect(jsonPath("$.data.results[0].code").value(ErrorCode.TASK_ASSIGNEE_NOT_IN_WORKSPACE.getCode()));

        bulk(ws.admin(), ws, "assign", assignBody(List.of(item(t1, 1)), null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.results[0].ok").value(true));
        Task unassigned = reload(t1);
        assertNull(unassigned.getAssigneeId());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, unassigned.getStatus());
        // Spec v2 R3': back in the queue = no assignee AND no deadline (the assignment itself had kept it).
        assertNull(unassigned.getDeadline(), "bulk unassign clears the deadline with the assignee");
    }

    @Test
    void bulkUpdateMergesLinkSubfieldsIntoEachTasksOwnPackedString() throws Exception {
        Ws ws = newWorkspace("bulk_links");
        Task packed = taskRepository.save(taskBuilder(ws, TaskStatusCatalog.IN_PROGRESS, null)
                .resources("RAW: a1 | BROLL: b1 | SUBMISSION: s1").references("REF:r1 | SCRIPT:sc1").build());
        Task legacy = taskRepository.save(taskBuilder(ws, TaskStatusCatalog.IN_PROGRESS, null)
                .resources("https://legacy-raw.example").references("https://legacy-ref.example").build());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", List.of(item(packed, 0), item(legacy, 0)));
        body.put("notesVi", "ghi chú lô");
        body.put("links", Map.of("linkBroll", "x", "scriptLink", "y"));
        bulk(ws.admin(), ws, "update", body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(2));

        Task packedAfter = reload(packed);
        assertEquals("RAW: a1 | BROLL: x | SUBMISSION: s1", packedAfter.getResources());
        assertEquals("REF:r1 | SCRIPT:y", packedAfter.getReferences());
        assertEquals("ghi chú lô", packedAfter.getNotesVi());

        Task legacyAfter = reload(legacy);
        assertEquals("RAW: https://legacy-raw.example | BROLL: x | SUBMISSION: ", legacyAfter.getResources(),
                "chuỗi cũ không tiền tố là link RAW — phải được giữ, không bị ghi đè bằng link của task kia");
        assertEquals("REF:https://legacy-ref.example | SCRIPT:y", legacyAfter.getReferences());
    }

    @Test
    void bulkUpdateNeedsAtLeastOneFieldAndRejectsNegativeMoney() throws Exception {
        Ws ws = newWorkspace("bulk_update_empty");
        Task task = newTask(ws, TaskStatusCatalog.IN_PROGRESS, null);

        bulk(ws.admin(), ws, "update", Map.of("items", List.of(item(task, 0))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
        bulk(ws.admin(), ws, "update", Map.of("items", List.of(item(task, 0)), "value", -1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(ErrorCode.BAD_REQUEST.getCode()));
        assertEquals(0, reload(task).getVersion());
    }

    // ---------------------------------------------------------------------------------------------------------------
    // fixtures
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * Spec v2 §11 row 11-11 (W5-A): completing in the bulk bar is the status menu's completion, once per task — the editor
     * gets "Task completed" with the wage, in-app + email (the gate claimed it), with the task to open; the admin who did it
     * is never told (11-G1).
     */
    @Test
    void completingInBulkSendsEachEditorTheirWage_11_11() throws Exception {
        Ws ws = newWorkspace("bulk_done");
        User editor = newMember(ws, "bulk_done_editor", WorkspaceRole.MEMBER);
        Task t1 = taskRepository.save(taskBuilder(ws, TaskStatusCatalog.REVIEW_A2, editor.getId())
                .wageVND(new java.math.BigDecimal("1200000")).build());
        Task t2 = taskRepository.save(taskBuilder(ws, TaskStatusCatalog.REVIEW_A2, editor.getId())
                .wageVND(new java.math.BigDecimal("300000")).build());

        bulk(ws.admin(), ws, "status", statusBody(List.of(item(t1, 0), item(t2, 0)), TaskStatusCatalog.COMPLETED))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.succeeded").value(2));

        for (Task t : List.of(t1, t2)) {
            assertEquals(TaskStatusCatalog.COMPLETED, reload(t).getStatus());
            List<xyz.hustlytasker.notification.entity.Notification> done = notificationRepository.findAll().stream()
                    .filter(n -> editor.getId().equals(n.getUserId()) && t.getId().equals(n.getTaskId())
                            && "Task completed".equals(n.getTitle()))
                    .toList();
            assertEquals(1, done.size(), "one notice per completed task");
            assertTrue(done.get(0).getBody().contains("Your wage for this task: "
                    + (t == t1 ? "1,200,000" : "300,000") + " VND."), done.get(0).getBody());
            assertTrue(done.get(0).getEmailSentAt() != null, "11-11: the wage goes by email");
        }
        assertTrue(notificationRepository.findAll().stream().noneMatch(n -> ws.admin().getId().equals(n.getUserId())
                && "Task completed".equals(n.getTitle())), "never the admin who completed them");
    }

    record Ws(Profile profile, Workspace workspace, User admin) {
        String id() {
            return workspace.getId();
        }
    }

    private Ws newWorkspace(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace workspace = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        User admin = newUser(tag + "_admin", UserRole.USER);
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(admin.getId()).workspaceId(workspace.getId()).role(WorkspaceRole.ADMIN).build());
        return new Ws(profile, workspace, admin);
    }

    private User newMember(Ws ws, String tag, WorkspaceRole role) {
        User user = newUser(tag, UserRole.USER);
        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(user.getId()).workspaceId(ws.id()).role(role).build());
        return user;
    }

    private User newUser(String tag, UserRole role) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(role).sessionVersion(0).emailVerified(true).build());
    }

    private Task.TaskBuilder taskBuilder(Ws ws, String status, String assigneeId) {
        return Task.builder().title("T_" + UUID.randomUUID()).workspaceId(ws.id()).profileId(ws.profile().getId())
                .status(status).assigneeId(assigneeId).isArchived(false).isPenalized(false).version(0);
    }

    private Task newTask(Ws ws, String status, String assigneeId) {
        return taskRepository.save(taskBuilder(ws, status, assigneeId).build());
    }

    private Task reload(Task task) {
        return taskRepository.findById(task.getId()).orElseThrow();
    }

    private void seedSubscription(Profile profile, PlanCode plan, SubscriptionStatus status, LocalDateTime periodEnd) {
        PlanSubscription s = subscriptionRepository.save(PlanSubscription.builder()
                .ownerProfileId(profile.getId()).planCode(plan).status(status).billingInterval(BillingInterval.MONTH)
                .currentPeriodStart(periodEnd.minusMonths(1)).currentPeriodEnd(periodEnd).build());
        subscriptionMemberRepository.save(PlanSubscriptionMember.builder()
                .subscriptionId(s.getId()).profileId(profile.getId()).addedAt(LocalDateTime.now()).build());
    }

    private static Map<String, Object> item(Task task, int version) {
        return Map.of("taskId", task.getId(), "version", version);
    }

    private static Map<String, Object> statusBody(List<Map<String, Object>> items, String status) {
        return Map.of("items", items, "status", status);
    }

    private static Map<String, Object> assignBody(List<Map<String, Object>> items, String assigneeId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("items", items);
        body.put("assigneeId", assigneeId);
        return body;
    }

    private static Map<String, Map<String, Object>> routes(List<Map<String, Object>> items, String assigneeId) {
        Map<String, Map<String, Object>> routes = new LinkedHashMap<>();
        routes.put("status", statusBody(items, TaskStatusCatalog.CANCELLED));
        routes.put("assign", assignBody(items, assigneeId));
        routes.put("update", Map.of("items", items, "notesVi", "x"));
        return routes;
    }

    private ResultActions bulk(User caller, Ws ws, String route, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + ws.id() + "/tasks/bulk/" + route)
                .with(csrf())
                .header("Authorization", bearer(caller))
                .contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
