package xyz.hustlytasker.task;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.entity.ClientTier;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.payroll.entity.PayrollPeriod;
import xyz.hustlytasker.payroll.entity.PayrollPeriodStatus;
import xyz.hustlytasker.payroll.repository.PayrollPeriodRepository;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.entity.TagCategory;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskColumn;
import xyz.hustlytasker.task.entity.TaskColumnType;
import xyz.hustlytasker.task.entity.TaskKind;
import xyz.hustlytasker.task.repository.ProjectFolderRepository;
import xyz.hustlytasker.task.repository.TagCategoryRepository;
import xyz.hustlytasker.task.repository.TaskColumnRepository;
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
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * "Duplicate task" — {@code POST /workspaces/{ws}/tasks/{taskId}/duplicate} on a real Postgres: the defaults (everything but
 * the assignee), each group unticked, the Money gate (1615) when a price or pay is copied, the create's access rule (a MEMBER
 * gets 403), the payroll period (only an OPEN one is kept), removed people (never copied), resource items (the same stored
 * file, no new upload), a DOCUMENT's text (without its revisions or comments) and the source left untouched.
 */
class TaskDuplicateIntegrationTest extends AbstractIntegrationTest {

    @Autowired MockMvc mockMvc;
    @Autowired JwtUtil jwtUtil;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserRepository userRepository;
    @Autowired ProfileRepository profileRepository;
    @Autowired ProfileAccessRepository profileAccessRepository;
    @Autowired WorkspaceRepository workspaceRepository;
    @Autowired WorkspaceMemberRepository workspaceMemberRepository;
    @Autowired ClientRepository clientRepository;
    @Autowired ProjectFolderRepository projectFolderRepository;
    @Autowired TagCategoryRepository tagCategoryRepository;
    @Autowired TaskColumnRepository taskColumnRepository;
    @Autowired TaskRepository taskRepository;
    @Autowired PayrollPeriodRepository payrollPeriodRepository;

    private static final List<String> GROUPS = List.of("notes", "links", "files", "tags", "properties", "type", "deadline",
            "manager", "assignee", "clientPrice", "editorPay", "payrollPeriod", "document");

    // ============================================================== defaults

    @Test
    void theDefaultsCopyEveryGroupButTheAssignee_andTheCopyStartsFresh() throws Exception {
        Fixture f = fixture("dup_defaults");
        Source s = source(f, TaskKind.MEDIA);
        Snapshot before = snapshot(s.task());

        String body = json(duplicate(f.owner(), f, s.task(), Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Copy of " + s.task().getTitle()))
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.WAITING_FOR_ASSIGN))
                .andExpect(jsonPath("$.data.assigneeId").doesNotExist())
                .andExpect(jsonPath("$.data.clientPrice").value(40))
                .andExpect(jsonPath("$.data.editorAmount").value(20)));
        Task copy = reload(JsonPath.read(body, "$.data.id"));
        Task src = s.task();

        assertNotEquals(src.getId(), copy.getId());
        // Always carried.
        assertEquals(src.getClientId(), copy.getClientId());
        assertEquals(src.getProjectFolderId(), copy.getProjectFolderId());
        assertEquals(TaskKind.MEDIA, copy.getKind());
        assertEquals(f.ws().getId(), copy.getWorkspaceId());
        assertEquals(f.profile().getId(), copy.getProfileId());
        // The default groups.
        assertEquals("Long form", copy.getType());
        assertEquals(src.getDeadline(), copy.getDeadline());
        assertEquals(Boolean.TRUE, copy.getDeadlineAllDay(), "V108: all three deadline fields are copied");
        assertEquals("Europe/London", copy.getDeadlineTimeZone());
        assertEquals(Boolean.TRUE, JsonPath.read(body, "$.data.deadlineAllDay"));
        assertEquals("Europe/London", JsonPath.read(body, "$.data.deadlineTimeZone"));
        assertEquals(src.getDeadline().toInstant(java.time.ZoneOffset.UTC).toString(), JsonPath.read(body, "$.data.deadline"));
        assertEquals(src.getNotesEn(), copy.getNotesEn());
        assertEquals(src.getNotesVi(), copy.getNotesVi());
        assertEquals(f.manager().getId(), copy.getManagerId());
        assertEquals(f.olderOpen().getId(), copy.getPayrollPeriodId(), "the source's OPEN period, not the newest one");
        assertEquals(src.getReferences(), copy.getReferences());
        assertEquals(src.getResources(), copy.getResources());
        assertEquals(src.getCollectFilesLink(), copy.getCollectFilesLink());
        assertEquals(src.getSubmissionFolder(), copy.getSubmissionFolder());
        // Money exactly as stored on the source — never converted again at today's rate.
        assertEquals("EUR", copy.getClientCurrency());
        assertSame("40", copy.getClientPrice());
        assertSame("43.5", copy.getJobPriceUSD());
        assertSame("25000", copy.getExchangeRate());
        assertEquals("USD", copy.getEditorCurrency());
        assertSame("20", copy.getEditorAmount());
        assertSame("500000", copy.getWageVND());
        assertSame("500000", copy.getValue());
        assertSame("587500", copy.getProfitVND()); // 43.5 × 25000 − 500000
        // Fresh like a create: no assignee, the queue status, nothing of the source's life.
        assertNull(copy.getAssigneeId());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, copy.getStatus());
        assertNull(copy.getClaimedAt());
        assertNull(copy.getFileLink());
        assertNull(copy.getProductLink());
        assertNull(copy.getClientFeedback());
        assertNull(copy.getInvoiceId());
        assertFalse(copy.getIsArchived());
        assertEquals(0, count("SELECT count(*) FROM \"TaskComment\" WHERE \"taskId\"=?", copy.getId()));
        assertEquals(0, count("SELECT count(*) FROM \"TaskStatusHistory\" WHERE \"taskId\"=?", copy.getId()));
        // Side tables: tags, custom property values, every resource item — files by reference only.
        assertEquals(Set.of(s.tagId()), Set.copyOf(jdbc.queryForList(
                "SELECT \"tagCategoryId\" FROM \"TaskTag\" WHERE \"taskId\"=?", String.class, copy.getId())));
        assertEquals("Mixed in 4K", jdbc.queryForObject("SELECT value FROM \"TaskColumnValue\" WHERE \"taskId\"=? AND \"columnId\"=?",
                String.class, copy.getId(), s.columnId()));
        assertEquals(items(src.getId()), items(copy.getId()), "same slots, kinds, links, files, labels and order");
        assertEquals(s.fileId(), jdbc.queryForObject("SELECT \"resourceFileId\" FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND kind='FILE'",
                String.class, copy.getId()), "the copy points at the same stored file");
        assertEquals(1, count("SELECT count(*) FROM \"ResourceFile\" WHERE \"profileId\"=?", f.profile().getId()),
                "no new upload");
        assertTrue(Set.of(copy.getPropertySet()).containsAll(Set.of(src.getPropertySet())));

        assertEquals(before, snapshot(reload(src.getId())), "the source is untouched");
    }

    // ============================================================== each group unticked

    @Test
    void untickingEveryGroupLeavesEachOneAsAPlainCreateWouldHaveIt() throws Exception {
        Fixture f = fixture("dup_none");
        Source s = source(f, TaskKind.MEDIA);
        Map<String, Object> none = new HashMap<>();
        GROUPS.forEach(g -> none.put(g, false));

        String body = json(duplicate(f.owner(), f, s.task(), Map.of("title", "  Second cut  ", "include", none))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.title").value("Second cut")));
        Task copy = reload(JsonPath.read(body, "$.data.id"));

        // Still the same project, subfolder and kind.
        assertEquals(s.task().getClientId(), copy.getClientId());
        assertEquals(s.task().getProjectFolderId(), copy.getProjectFolderId());
        assertNull(copy.getNotesEn());
        assertNull(copy.getNotesVi());
        assertNull(copy.getReferences());
        assertNull(copy.getResources());
        assertNull(copy.getCollectFilesLink());
        assertNull(copy.getSubmissionFolder());
        assertEquals(0, count("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"taskId\"=?", copy.getId()));
        assertEquals(0, count("SELECT count(*) FROM \"TaskTag\" WHERE \"taskId\"=?", copy.getId()));
        assertEquals(0, count("SELECT count(*) FROM \"TaskColumnValue\" WHERE \"taskId\"=?", copy.getId()));
        assertEquals("FULL", copy.getPropertySetOrigin(), "a plain create's property set");
        assertEquals("Short form", copy.getType());
        assertNull(copy.getDeadline());
        assertEquals(f.owner().getId(), copy.getManagerId(), "no Manager copied: the creator, as on every create ([ADD-11] a)");
        assertNull(copy.getAssigneeId());
        assertEquals(f.newestOpen().getId(), copy.getPayrollPeriodId(), "a plain create's period: the newest OPEN one");
        assertEquals("USD", copy.getClientCurrency());
        assertEquals("VND", copy.getEditorCurrency());
        assertSame("0", copy.getJobPriceUSD());
        assertSame("0", copy.getClientPrice());
        assertSame("0", copy.getWageVND());
        assertSame("0", copy.getValue());
        assertSame("0", copy.getEditorAmount());

        // One group at a time: only that group is left out.
        for (String group : List.of("notes", "links", "files", "tags", "properties", "type", "deadline", "manager",
                "clientPrice", "editorPay", "payrollPeriod")) {
            Task one = reload(JsonPath.read(json(duplicate(f.owner(), f, s.task(), Map.of("include", Map.of(group, false)))
                    .andExpect(status().isOk())), "$.data.id"));
            switch (group) {
                case "notes" -> assertNull(one.getNotesEn(), group);
                case "links" -> {
                    assertNull(one.getReferences(), group);
                    assertEquals(0, count("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND kind='URL'", one.getId()));
                    assertEquals(1, count("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND kind='FILE'", one.getId()));
                }
                case "files" -> {
                    assertEquals(0, count("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND kind='FILE'", one.getId()));
                    assertEquals(3, count("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"taskId\"=? AND kind='URL'", one.getId()));
                }
                case "tags" -> assertEquals(0, count("SELECT count(*) FROM \"TaskTag\" WHERE \"taskId\"=?", one.getId()));
                case "properties" -> {
                    assertEquals(0, count("SELECT count(*) FROM \"TaskColumnValue\" WHERE \"taskId\"=?", one.getId()));
                    assertEquals("FULL", one.getPropertySetOrigin());
                }
                case "type" -> assertEquals("Short form", one.getType());
                case "deadline" -> assertNull(one.getDeadline());
                case "manager" -> assertEquals(f.owner().getId(), one.getManagerId());
                case "clientPrice" -> {
                    assertSame("0", one.getClientPrice());
                    assertEquals("USD", one.getClientCurrency());
                    assertSame("20", one.getEditorAmount());
                }
                case "editorPay" -> {
                    assertSame("0", one.getWageVND());
                    assertEquals("VND", one.getEditorCurrency());
                    assertSame("40", one.getClientPrice());
                }
                case "payrollPeriod" -> assertEquals(f.newestOpen().getId(), one.getPayrollPeriodId());
                default -> throw new IllegalStateException(group);
            }
            if (!group.equals("notes")) {
                assertEquals(s.task().getNotesEn(), one.getNotesEn(), "the other groups are still copied when " + group + " is unticked");
            }
            if (!group.equals("type")) {
                assertEquals("Long form", one.getType(), group);
            }
        }
    }

    @Test
    void theAssigneeIsCopiedOnlyWhenTicked_throughTheCreateGates() throws Exception {
        Fixture f = fixture("dup_assignee");
        Source s = source(f, TaskKind.MEDIA);

        String body = json(duplicate(f.owner(), f, s.task(), Map.of("include", Map.of("assignee", true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assigneeId").value(f.editor().getId()))
                .andExpect(jsonPath("$.data.status").value(TaskStatusCatalog.ASSIGNED)));
        Task copy = reload(JsonPath.read(body, "$.data.id"));
        assertEquals(f.owner().getId(), copy.getAssignedById());
        assertEquals(f.manager().getId(), copy.getManagerId(), "the rest of the defaults still apply");
    }

    // ============================================================== money, access

    @Test
    void moneyIsRefusedForAnAdminWithoutMoney_whenRequested_andAllowedWhenNot() throws Exception {
        Fixture f = fixture("dup_money");
        Source s = source(f, TaskKind.MEDIA);
        int tasksBefore = count("SELECT count(*) FROM \"Task\" WHERE \"workspaceId\"=?", f.ws().getId());

        duplicate(f.supervisor(), f, s.task(), Map.of()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.VIEW_NOT_PERMITTED.getCode()));
        duplicate(f.supervisor(), f, s.task(), Map.of("include", Map.of("clientPrice", false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.VIEW_NOT_PERMITTED.getCode()));
        duplicate(f.supervisor(), f, s.task(), Map.of("include", Map.of("editorPay", false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(ErrorCode.VIEW_NOT_PERMITTED.getCode()));
        assertEquals(tasksBefore, count("SELECT count(*) FROM \"Task\" WHERE \"workspaceId\"=?", f.ws().getId()),
                "nothing written");

        String body = json(duplicate(f.supervisor(), f, s.task(),
                Map.of("include", Map.of("clientPrice", false, "editorPay", false))).andExpect(status().isOk()));
        Task copy = reload(JsonPath.read(body, "$.data.id"));
        assertSame("0", copy.getClientPrice());
        assertSame("0", copy.getJobPriceUSD());
        assertSame("0", copy.getWageVND());
        assertSame("0", copy.getEditorAmount());
        assertEquals(s.task().getNotesEn(), copy.getNotesEn());

        // Granted Money over the project, the same person copies the price too.
        xyz.hustlytasker.support.TestAccess.grant(jdbc, f.ws().getId(), f.supervisor().getId(), "VIEW_MONEY");
        Task priced = reload(JsonPath.read(json(duplicate(f.supervisor(), f, s.task(), Map.of()).andExpect(status().isOk())),
                "$.data.id"));
        assertSame("40", priced.getClientPrice());
        assertSame("500000", priced.getWageVND());
    }

    @Test
    void aMemberCannotDuplicate_andATaskOfAnotherWorkspaceIsNotFound() throws Exception {
        Fixture f = fixture("dup_member");
        Source s = source(f, TaskKind.MEDIA);
        int tasksBefore = count("SELECT count(*) FROM \"Task\" WHERE \"workspaceId\"=?", f.ws().getId());

        duplicate(f.editor(), f, s.task(), Map.of("include", Map.of("clientPrice", false, "editorPay", false)))
                .andExpect(status().isForbidden());
        duplicate(f.editor(), f, s.task(), Map.of()).andExpect(status().isForbidden());
        assertEquals(tasksBefore, count("SELECT count(*) FROM \"Task\" WHERE \"workspaceId\"=?", f.ws().getId()));

        Fixture other = fixture("dup_other");
        mockMvc.perform(post("/api/v1/workspaces/" + other.ws().getId() + "/tasks/" + s.task().getId() + "/duplicate")
                        .with(csrf()).header("Authorization", bearer(other.owner())).contentType("application/json")
                        .content("{}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(ErrorCode.TASK_NOT_FOUND.getCode()));
        // The owner of the source's workspace naming another workspace in the path: the same 404.
        mockMvc.perform(post("/api/v1/workspaces/" + other.ws().getId() + "/tasks/" + s.task().getId() + "/duplicate")
                        .with(csrf()).header("Authorization", bearer(f.owner())).contentType("application/json")
                        .content("{}"))
                .andExpect(status().isNotFound());
    }

    // ============================================================== period, removed people

    @Test
    void aLockedOrClosedPeriodIsNotCopied_theCopyTakesThePlainDefault() throws Exception {
        Fixture f = fixture("dup_period");
        Source s = source(f, TaskKind.MEDIA);
        PayrollPeriod locked = period(f, "Locked", PayrollPeriodStatus.LOCKED, 5);
        PayrollPeriod closed = period(f, "Closed", PayrollPeriodStatus.CLOSED, 6);

        jdbc.update("UPDATE \"Task\" SET \"payrollPeriodId\"=? WHERE id=?", locked.getId(), s.task().getId());
        Task fromLocked = reload(JsonPath.read(json(duplicate(f.owner(), f, s.task(), Map.of()).andExpect(status().isOk())),
                "$.data.id"));
        assertEquals(f.newestOpen().getId(), fromLocked.getPayrollPeriodId());

        jdbc.update("UPDATE \"Task\" SET \"payrollPeriodId\"=? WHERE id=?", closed.getId(), s.task().getId());
        Task fromClosed = reload(JsonPath.read(json(duplicate(f.owner(), f, s.task(), Map.of()).andExpect(status().isOk())),
                "$.data.id"));
        assertEquals(f.newestOpen().getId(), fromClosed.getPayrollPeriodId());
    }

    @Test
    void aRemovedManagerOrAssigneeIsNeverCopied() throws Exception {
        Fixture f = fixture("dup_removed");
        Source s = source(f, TaskKind.MEDIA);
        jdbc.update("DELETE FROM \"WorkspaceMember\" WHERE \"userId\" IN (?,?) AND \"workspaceId\"=?",
                f.manager().getId(), f.editor().getId(), f.ws().getId());

        String body = json(duplicate(f.owner(), f, s.task(), Map.of("include", Map.of("assignee", true, "manager", true)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.managerRemoved").value(false))
                .andExpect(jsonPath("$.data.assigneeRemoved").value(false)));
        Task copy = reload(JsonPath.read(body, "$.data.id"));
        assertNotEquals(f.manager().getId(), copy.getManagerId());
        assertEquals(f.owner().getId(), copy.getManagerId(), "the plain create's Manager instead: the creator");
        assertNull(copy.getAssigneeId());
        assertEquals(TaskStatusCatalog.WAITING_FOR_ASSIGN, copy.getStatus());
    }

    // ============================================================== document

    @Test
    void aDocumentsTextIsCopied_butNotItsRevisionsOrComments() throws Exception {
        Fixture f = fixture("dup_doc");
        Source s = source(f, TaskKind.DOCUMENT);

        String body = json(duplicate(f.owner(), f, s.task(), Map.of()).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("DOCUMENT")));
        Task copy = reload(JsonPath.read(body, "$.data.id"));
        assertEquals("<p>Script v3</p>", copy.getDocument());
        assertEquals(1, copy.getDocumentVersion(), "the copy's first saved text");
        assertEquals(f.owner().getId(), copy.getDocumentUpdatedById());
        assertEquals(0, count("SELECT count(*) FROM \"TaskDocumentRevision\" WHERE \"taskId\"=?", copy.getId()));
        assertEquals(0, count("SELECT count(*) FROM \"TaskDocumentComment\" WHERE \"taskId\"=?", copy.getId()));
        assertEquals(0, count("SELECT count(*) FROM \"TaskComment\" WHERE \"taskId\"=?", copy.getId()));
        assertEquals(2, count("SELECT count(*) FROM \"TaskDocumentRevision\" WHERE \"taskId\"=?", s.task().getId()));

        Task blank = reload(JsonPath.read(json(duplicate(f.owner(), f, s.task(), Map.of("include", Map.of("document", false)))
                .andExpect(status().isOk())), "$.data.id"));
        assertNull(blank.getDocument());
        assertEquals(0, blank.getDocumentVersion());
    }

    // ============================================================== idempotency

    @Test
    void theSameIdempotencyKeyAnswersTheSameCopy() throws Exception {
        Fixture f = fixture("dup_idem");
        Source s = source(f, TaskKind.MEDIA);
        String key = "dup-" + UUID.randomUUID();
        String first = JsonPath.read(json(duplicate(f.owner(), f, s.task(), Map.of("idempotencyKey", key))
                .andExpect(status().isOk())), "$.data.id");
        String second = JsonPath.read(json(duplicate(f.owner(), f, s.task(), Map.of("idempotencyKey", key))
                .andExpect(status().isOk())), "$.data.id");
        assertEquals(first, second);
        assertEquals(1, count("SELECT count(*) FROM \"Task\" WHERE \"workspaceId\"=? AND title=?", f.ws().getId(),
                "Copy of " + s.task().getTitle()));
    }

    // ---------------------------------------------------------------------------------------------------------------

    record Fixture(Profile profile, Workspace ws, Client project, ProjectFolder folder, User owner, User supervisor,
                   User manager, User editor, PayrollPeriod olderOpen, PayrollPeriod newestOpen) {
    }

    record Source(Task task, String tagId, String columnId, String fileId) {
    }

    /** What must not change on the source. */
    record Snapshot(Integer version, String title, String status, String assigneeId, String managerId, String period,
                    String notesEn, int items, int tags, int values, String document, Integer documentVersion) {
    }

    /**
     * Owner = board OWNER + agency OWNER (Money by role). Supervisor = board ADMIN, agency USER, no grant (Money = Off).
     * Manager = a second board ADMIN. Editor = board MEMBER. Two OPEN periods: the older one is the source's.
     */
    private Fixture fixture(String tag) {
        Profile profile = profileRepository.save(Profile.builder().name(tag + "_p_" + UUID.randomUUID()).build());
        Workspace ws = workspaceRepository.save(Workspace.builder().name(tag + "_ws_" + UUID.randomUUID())
                .profileId(profile.getId()).status(WorkspaceStatus.ACTIVE).build());
        Client project = clientRepository.save(Client.builder().name(tag + "_project_" + UUID.randomUUID())
                .profileId(profile.getId()).status("ACTIVE").tier(ClientTier.standard).inputQuality(3)
                .paymentRating(3).depositBalance(BigDecimal.ZERO).updatedAt(LocalDateTime.now()).build());
        ProjectFolder folder = projectFolderRepository.save(ProjectFolder.builder()
                .workspaceId(ws.getId()).clientId(project.getId()).name("Shorts").build());
        User owner = member(ws, profile, tag + "_owner", WorkspaceRole.OWNER, ProfileRole.OWNER);
        User supervisor = member(ws, profile, tag + "_sup", WorkspaceRole.ADMIN, ProfileRole.USER);
        User manager = member(ws, profile, tag + "_mgr", WorkspaceRole.ADMIN, ProfileRole.USER);
        User editor = member(ws, profile, tag + "_ed", WorkspaceRole.MEMBER, ProfileRole.USER);
        Fixture partial = new Fixture(profile, ws, project, folder, owner, supervisor, manager, editor, null, null);
        PayrollPeriod older = period(partial, "September", PayrollPeriodStatus.OPEN, 3);
        PayrollPeriod newest = period(partial, "October", PayrollPeriodStatus.OPEN, 1);
        return new Fixture(profile, ws, project, folder, owner, supervisor, manager, editor, older, newest);
    }

    private User member(Workspace ws, Profile profile, String tag, WorkspaceRole role, ProfileRole agencyRole) {
        String name = tag + "_" + UUID.randomUUID().toString().substring(0, 8);
        User user = userRepository.save(User.builder().username(name).email(name + "@example.com")
                .role(UserRole.USER).sessionVersion(0).emailVerified(true).build());
        workspaceMemberRepository.save(WorkspaceMember.builder().userId(user.getId()).workspaceId(ws.getId()).role(role).build());
        profileAccessRepository.save(ProfileAccess.builder().userId(user.getId()).profileId(profile.getId())
                .role(agencyRole).build());
        return user;
    }

    private PayrollPeriod period(Fixture f, String name, PayrollPeriodStatus status, int daysAgo) {
        LocalDateTime now = LocalDateTime.now();
        PayrollPeriod period = payrollPeriodRepository.save(PayrollPeriod.builder().workspaceId(f.ws().getId())
                .profileId(f.profile().getId()).name(name).status(status)
                .lockedAt(status.isLockedOrClosed() ? now : null)
                .closedAt(status == PayrollPeriodStatus.CLOSED ? now : null)
                .build());
        jdbc.update("UPDATE \"PayrollPeriod\" SET \"createdAt\" = ? WHERE id = ?", now.minusDays(daysAgo), period.getId());
        return period;
    }

    /**
     * A task in the middle of its life: held by the editor, in progress, priced in EUR/USD at a stored rate unlike today's,
     * with notes, links (packed and as items), one stored file, a tag, a custom property value, a comment — and, for a
     * DOCUMENT, a text with two revisions and a note on it.
     */
    private Source source(Fixture f, TaskKind kind) {
        TaskColumn column = taskColumnRepository.save(TaskColumn.builder().profileId(f.profile().getId())
                .clientId(f.project().getId()).name("Audio").type(TaskColumnType.TEXT).build());
        Task.TaskBuilder builder = Task.builder().title("Reel " + UUID.randomUUID().toString().substring(0, 6))
                .workspaceId(f.ws().getId()).profileId(f.profile().getId()).clientId(f.project().getId())
                .projectFolderId(f.folder().getId()).kind(kind).type("Long form")
                // V108: an all-day London deadline — the copy must carry the moment, the all-day flag and the zone.
                .deadline(xyz.hustlytasker.task.util.TaskDeadlines.endOfDay(java.time.LocalDate.now().plusDays(7),
                        java.time.ZoneId.of("Europe/London")))
                .deadlineAllDay(true).deadlineTimeZone("Europe/London")
                .notesEn("<p>Cut on the beat</p>").notesVi("<p>Cắt theo nhịp</p>")
                .references("ref=https://example.com/ref|script=https://example.com/script")
                .resources("raw=https://example.com/raw|broll=|submission=https://example.com/sub")
                .collectFilesLink("https://example.com/collect").submissionFolder("https://example.com/sub")
                .fileLink("https://example.com/delivery").productLink("https://example.com/final")
                .clientFeedback("More bass")
                .managerId(f.manager().getId()).assigneeId(f.editor().getId()).assignedById(f.owner().getId())
                .status(TaskStatusCatalog.IN_PROGRESS).claimedAt(LocalDateTime.now().minusDays(1))
                .payrollPeriodId(f.olderOpen().getId())
                .clientCurrency("EUR").clientPrice(new BigDecimal("40")).jobPriceUSD(new BigDecimal("43.5"))
                .exchangeRate(new BigDecimal("25000"))
                .editorCurrency("USD").editorAmount(new BigDecimal("20"))
                .wageVND(new BigDecimal("500000")).value(new BigDecimal("500000"))
                .profitVND(new BigDecimal("587500"))
                .propertySet(new String[]{"ASSIGNEE", "DEADLINE", "PRICING", "TAGS", "RAW_FOOTAGE", "REFERENCES",
                        "COLLECT_FILES", "SUBMISSION_FOLDER", "col:" + column.getId()})
                .propertySetOrigin("CUSTOM")
                .isArchived(false).version(3);
        if (kind == TaskKind.DOCUMENT) {
            builder.document("<p>Script v3</p>").documentVersion(3);
        }
        Task task = taskRepository.save(builder.build());

        TagCategory tag = tagCategoryRepository.save(TagCategory.builder().name("Urgent").userId(f.owner().getId())
                .profileId(f.profile().getId()).workspaceId(f.ws().getId()).build());
        jdbc.update("INSERT INTO \"TaskTag\" (id,\"taskId\",\"tagCategoryId\") VALUES (?,?,?)",
                UUID.randomUUID().toString(), task.getId(), tag.getId());
        jdbc.update("INSERT INTO \"TaskColumnValue\" (id,\"columnId\",\"taskId\",\"profileId\",value) VALUES (?,?,?,?,?)",
                UUID.randomUUID().toString(), column.getId(), task.getId(), f.profile().getId(), "Mixed in 4K");

        String fileId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO \"ResourceFile\" (id,\"profileId\",\"workspaceId\",\"r2Key\",\"stagingKey\",\"taskId\",\"fileName\","
                        + "\"contentType\",\"sizeBytes\",status,\"uploadedById\",\"idempotencyKey\",\"readyAt\",\"expiresAt\") "
                        + "VALUES (?,?,?,?,?,?,?,?,?,'READY',?,?,now(),now() + INTERVAL '1 day')",
                fileId, f.profile().getId(), f.ws().getId(), "final/" + fileId, "staging/" + fileId, task.getId(),
                "brief.pdf", "application/pdf", 1024L, f.owner().getId(), "k-" + fileId);
        item(task, "RAW_FOOTAGE", "URL", "https://example.com/raw", null, 0);
        item(task, "RAW_FOOTAGE", "URL", "https://example.com/raw-2", null, 1);
        item(task, "REFERENCES", "URL", "https://example.com/ref", null, 0);
        item(task, "SCRIPT", "FILE", null, fileId, 0);

        jdbc.update("INSERT INTO \"TaskComment\" (id,\"taskId\",\"authorType\",visibility,body,\"isDeleted\",\"createdAt\") "
                + "VALUES (?,?,'STAFF','INTERNAL','Looks good',false,now())", UUID.randomUUID().toString(), task.getId());
        if (kind == TaskKind.DOCUMENT) {
            for (int n = 1; n <= 2; n++) {
                jdbc.update("INSERT INTO \"TaskDocumentRevision\" (id,\"workspaceId\",\"taskId\",number,html) VALUES (?,?,?,?,?)",
                        UUID.randomUUID().toString(), f.ws().getId(), task.getId(), n, "<p>Script v" + n + "</p>");
            }
            jdbc.update("INSERT INTO \"TaskDocumentComment\" (id,\"workspaceId\",\"taskId\",body) VALUES (?,?,?,?)",
                    UUID.randomUUID().toString(), f.ws().getId(), task.getId(), "Tighten the intro");
        }
        return new Source(reload(task.getId()), tag.getId(), column.getId(), fileId);
    }

    private void item(Task task, String slot, String kind, String url, String fileId, int order) {
        jdbc.update("INSERT INTO \"TaskResourceItem\" (id,\"taskId\",\"workspaceId\",slot,kind,url,\"resourceFileId\",label,\"sortOrder\") "
                        + "VALUES (?,?,?,?,?,?,?,?,?)",
                UUID.randomUUID().toString(), task.getId(), task.getWorkspaceId(), slot, kind, url, fileId,
                url == null ? null : "Label " + order, order);
    }

    /** A task's resource items without their ids: slot, kind, link, file, label, order. */
    private List<String> items(String taskId) {
        return jdbc.queryForList("SELECT slot||'|'||kind||'|'||coalesce(url,'')||'|'||coalesce(\"resourceFileId\",'')||'|'"
                + "||coalesce(label,'')||'|'||\"sortOrder\" FROM \"TaskResourceItem\" WHERE \"taskId\"=? ORDER BY 1", String.class, taskId);
    }

    private Snapshot snapshot(Task t) {
        return new Snapshot(t.getVersion(), t.getTitle(), t.getStatus(), t.getAssigneeId(), t.getManagerId(),
                t.getPayrollPeriodId(), t.getNotesEn(),
                count("SELECT count(*) FROM \"TaskResourceItem\" WHERE \"taskId\"=?", t.getId()),
                count("SELECT count(*) FROM \"TaskTag\" WHERE \"taskId\"=?", t.getId()),
                count("SELECT count(*) FROM \"TaskColumnValue\" WHERE \"taskId\"=?", t.getId()),
                t.getDocument(), t.getDocumentVersion());
    }

    private Task reload(String id) {
        return taskRepository.findById(id).orElseThrow();
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static void assertSame(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    private ResultActions duplicate(User caller, Fixture f, Task source, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/v1/workspaces/" + f.ws().getId() + "/tasks/" + source.getId() + "/duplicate")
                .with(csrf()).header("Authorization", bearer(caller)).contentType("application/json")
                .content(objectMapper.writeValueAsString(body)));
    }

    private static String json(ResultActions actions) throws Exception {
        return actions.andReturn().getResponse().getContentAsString();
    }

    private String bearer(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getRole().name(), user.getSessionVersion());
    }
}
