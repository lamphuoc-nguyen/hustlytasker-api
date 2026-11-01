package xyz.hustlytasker.task.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.repository.CrossWorkspaceQuery;
import xyz.hustlytasker.task.entity.ClaimSource;
import xyz.hustlytasker.task.entity.InvoiceTaskStatus;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.entity.TaskKind;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface TaskRepository extends JpaRepository<Task, String> {
    /**
     * Appended to the workspace-wide task lists, the title search, the Calendar and the scoped reports (Production analytics,
     * Workload): a task whose project sits in the Trash is out of
     * every list until the project is restored (its tasks come back with it).
     */
    String TRASHED_PROJECT_EXCLUDED =
            "AND NOT EXISTS (SELECT 1 FROM Client trashed WHERE trashed.id = t.clientId AND trashed.status = 'SOFT_DELETED')";

    interface ClientRevenue {
        Integer getClientId();
        BigDecimal getRevenueUSD();
        BigDecimal getOpenRevenueUSD();
    }

    /** One scalar aggregation for the folder's brand table; never loads Task entities. */
    @Query("SELECT t.clientId AS clientId, " +
            "SUM(CASE WHEN t.status = :completed THEN t.jobPriceUSD ELSE 0 END) AS revenueUSD, " +
            "SUM(CASE WHEN t.status <> :completed AND t.status NOT IN :cancelled THEN t.jobPriceUSD ELSE 0 END) AS openRevenueUSD " +
            "FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND t.clientId IS NOT NULL AND t.jobPriceUSD IS NOT NULL " +
            TRASHED_PROJECT_EXCLUDED + " GROUP BY t.clientId")
    List<ClientRevenue> aggregateClientRevenueByWorkspaceId(@Param("workspaceId") String workspaceId,
                                                           @Param("completed") String completed,
                                                           @Param("cancelled") Collection<String> cancelled);

    @CrossWorkspaceQuery("Returns property keys, not Task rows; custom columns are restricted to the authorized profile and project/parent by task_property_catalog.")
    @Query(value = "SELECT unnest(task_property_catalog(:profileId,:clientId))", nativeQuery = true)
    List<String> propertyCatalog(@Param("profileId") String profileId, @Param("clientId") Integer clientId);

    /** Joins an existing mutation's transaction/version step. NULL legacy selections stay legacy. */
    @CrossWorkspaceQuery("Single primary-key update after the enclosing service authorized this task and its workspace; never a multi-task mutation or read.")
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE \"Task\" SET \"propertySet\"=task_property_add(\"propertySet\", CAST(:keys AS text[])) WHERE id=:id AND \"propertySet\" IS NOT NULL", nativeQuery = true)
    int enableProperties(@Param("id") String id, @Param("keys") String[] keys);


    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Task t set t.projectFolderId = null where t.workspaceId = :workspaceId and t.projectFolderId = :folderId")
    int unfileProjectFolder(String workspaceId, String folderId);

    // Probe pattern IDOR: lọc workspaceId ngay trong WHERE, task thật khác workspace và id ngẫu
    // nhiên trả về cùng Optional.empty() — không cần check quyền sở hữu riêng ở service.
    Optional<Task> findByIdAndWorkspaceId(String id, String workspaceId);

    // B4 danh sách: status/assigneeId đều optional (COALESCE-style null-check ngay trong JPQL thay
    // vì viết 4 derived method riêng cho từng tổ hợp filter).
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND (:status IS NULL OR t.status = :status) " +
            "AND (:assigneeId IS NULL OR t.assigneeId = :assigneeId) " + TRASHED_PROJECT_EXCLUDED)
    Page<Task> findByWorkspaceIdWithFilters(@Param("workspaceId") String workspaceId,
                                             @Param("status") String status,
                                             @Param("assigneeId") String assigneeId,
                                             Pageable pageable);

    // BG7 D1 (search_tasks của MCP): chỉ tìm theo title, cùng luật "bỏ task lưu trữ" của danh sách trên. {@code pattern} do service
    // dựng sẵn (đã hạ chữ thường, đã escape {@code \ % _}) — {@code ESCAPE '\'} ở đây là nửa còn lại của hợp đồng đó.
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND lower(t.title) LIKE :pattern ESCAPE '\\' " + TRASHED_PROJECT_EXCLUDED)
    Page<Task> searchByTitle(@Param("workspaceId") String workspaceId, @Param("pattern") String pattern, Pageable pageable);

    /** {@link #searchByTitle} for an editor: only the tasks assigned to them. */
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND t.assigneeId = :assigneeId AND lower(t.title) LIKE :pattern ESCAPE '\\' " + TRASHED_PROJECT_EXCLUDED)
    Page<Task> searchByTitleForAssignee(@Param("workspaceId") String workspaceId, @Param("assigneeId") String assigneeId,
                                        @Param("pattern") String pattern, Pageable pageable);

    /**
     * Editor scope — the projects an editor works in: the {@code clientId} of every live task assigned to them. Their
     * parent brands are added by the caller (the CRM module walks the tree).
     */
    @Query("SELECT DISTINCT t.clientId FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND t.assigneeId = :assigneeId AND t.clientId IS NOT NULL")
    List<Integer> findAssignedClientIds(@Param("workspaceId") String workspaceId, @Param("assigneeId") String assigneeId);

    /** Editor scope — the task-grouping folders that hold a live task assigned to the editor. */
    @Query("SELECT DISTINCT t.projectFolderId FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND t.assigneeId = :assigneeId AND t.projectFolderId IS NOT NULL")
    List<String> findAssignedProjectFolderIds(@Param("workspaceId") String workspaceId, @Param("assigneeId") String assigneeId);

    /** Editor scope — the ids of every task assigned to the editor (archived included: their history stays theirs). */
    @Query("SELECT t.id FROM Task t WHERE t.workspaceId = :workspaceId AND t.assigneeId = :assigneeId")
    List<String> findAssignedTaskIds(@Param("workspaceId") String workspaceId, @Param("assigneeId") String assigneeId);

    /** VX-E10 — every live task of a project (a brand plus its campaigns), for its progress figure. */
    List<Task> findByWorkspaceIdAndIsArchivedFalseAndClientIdIn(String workspaceId, Collection<Integer> clientIds);

    // Velox project page: same filters as above, narrowed to a set of clients (a brand plus its campaigns).
    // Callers never pass an empty collection — an unknown client short-circuits to an empty page in the service.
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND (:status IS NULL OR t.status = :status) " +
            "AND (:assigneeId IS NULL OR t.assigneeId = :assigneeId) " +
            "AND t.clientId IN :clientIds")
    Page<Task> findByWorkspaceIdWithFiltersAndClientIds(@Param("workspaceId") String workspaceId,
                                                        @Param("status") String status,
                                                        @Param("assigneeId") String assigneeId,
                                                        @Param("clientIds") Collection<Integer> clientIds,
                                                        Pageable pageable);

    // VX-D27 task filters: several assignees (plus "nobody"), task kinds and an optional client set, in one query so a big
    // project is filtered in the database — not in the browser over whatever page happened to load. The collections
    // are never empty (the service passes a sentinel with the matching any* flag), which keeps `IN` valid everywhere.
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND (:status IS NULL OR t.status = :status) " +
            "AND (:anyClient = true OR t.clientId IN :clientIds) " +
            "AND (:anyAssignee = true OR t.assigneeId IN :assigneeIds OR (:unassigned = true AND t.assigneeId IS NULL)) " +
            "AND (:anyKind = true OR t.kind IN :kinds) " +
            // Payroll period round A (§4.4): one period ("" = no id: the sentinel never matches), or the tasks without one.
            "AND (:anyPeriod = true OR (:withoutPeriod = true AND t.payrollPeriodId IS NULL) OR t.payrollPeriodId = :periodId) " +
            // Video review R1 (V08): one project subfolder ("" = no id: the sentinel never matches).
            "AND (:anyFolder = true OR t.projectFolderId = :projectFolderId) " + TRASHED_PROJECT_EXCLUDED)
    Page<Task> findForTaskList(@Param("workspaceId") String workspaceId,
                               @Param("status") String status,
                               @Param("anyClient") boolean anyClient,
                               @Param("clientIds") Collection<Integer> clientIds,
                               @Param("anyAssignee") boolean anyAssignee,
                               @Param("assigneeIds") Collection<String> assigneeIds,
                               @Param("unassigned") boolean unassigned,
                               @Param("anyKind") boolean anyKind,
                               @Param("kinds") Collection<TaskKind> kinds,
                               @Param("anyPeriod") boolean anyPeriod,
                               @Param("withoutPeriod") boolean withoutPeriod,
                               @Param("periodId") String periodId,
                               @Param("anyFolder") boolean anyFolder,
                               @Param("projectFolderId") String projectFolderId,
                               Pageable pageable);

    /**
     * Global View: one agency's list across the folders the caller belongs to, in one query. {@code managedFolders} and
     * {@code ownFolders} come from the caller's memberships: every task of a folder they manage, only their own in the others,
     * and the people filters narrow only the former, as on a folder's list. {@code finished} matters unless {@code anyFinished}:
     * true = completed tasks, false = the open ones. Cancelled tasks are archived, so they never appear. The collections are
     * never empty (the service passes a sentinel), like {@link #findForTaskList}.
     */
    @CrossWorkspaceQuery("Global View lists one agency across several folders; the folder ids are the caller's own memberships, "
            + "read by the service on every request (WorkspaceService.listMyWorkspaces), never ids from the request.")
    @Query("SELECT t FROM Task t WHERE t.isArchived = false " +
            "AND ((t.workspaceId IN :managedFolders " +
            "      AND (:anyAssignee = true OR t.assigneeId IN :assigneeIds OR (:unassigned = true AND t.assigneeId IS NULL))) " +
            "     OR (t.workspaceId IN :ownFolders AND t.assigneeId = :callerUserId)) " +
            "AND (:status IS NULL OR t.status = :status) " +
            "AND (:anyFinished = true OR (:finished = true AND t.status = :completed) OR (:finished = false AND t.status <> :completed)) " +
            "AND (:anyClient = true OR t.clientId IN :clientIds) " +
            "AND (:anyKind = true OR t.kind IN :kinds) " +
            "AND (:anyPeriod = true OR (:withoutPeriod = true AND t.payrollPeriodId IS NULL) OR t.payrollPeriodId = :periodId) " +
            "AND (:anyFolder = true OR t.projectFolderId = :projectFolderId) " +
            "AND (:anyTitle = true OR lower(t.title) LIKE :titlePattern ESCAPE '\\') " + TRASHED_PROJECT_EXCLUDED)
    Page<Task> findForGlobalList(@Param("managedFolders") Collection<String> managedFolders,
                                 @Param("ownFolders") Collection<String> ownFolders,
                                 @Param("callerUserId") String callerUserId,
                                 @Param("status") String status,
                                 @Param("anyFinished") boolean anyFinished,
                                 @Param("finished") boolean finished,
                                 @Param("completed") String completed,
                                 @Param("anyClient") boolean anyClient,
                                 @Param("clientIds") Collection<Integer> clientIds,
                                 @Param("anyAssignee") boolean anyAssignee,
                                 @Param("assigneeIds") Collection<String> assigneeIds,
                                 @Param("unassigned") boolean unassigned,
                                 @Param("anyKind") boolean anyKind,
                                 @Param("kinds") Collection<TaskKind> kinds,
                                 @Param("anyPeriod") boolean anyPeriod,
                                 @Param("withoutPeriod") boolean withoutPeriod,
                                 @Param("periodId") String periodId,
                                 @Param("anyFolder") boolean anyFolder,
                                 @Param("projectFolderId") String projectFolderId,
                                 @Param("anyTitle") boolean anyTitle,
                                 @Param("titlePattern") String titlePattern,
                                 Pageable pageable);

    // D4 getCancelledTasks — KHÔNG lọc isArchived=false như trên, vì task đã huỷ luôn có
    // isArchived=true (bất biến E2) nên bị chính filter đó loại mất.
    Page<Task> findByWorkspaceIdAndStatus(String workspaceId, String status, Pageable pageable);

    /**
     * Dùng cho {@code getCancelledTasks}: phải nhận CẢ hai chính tả của "đã huỷ" (xem
     * {@code TaskStatusCatalog.CANCELLED_ANY}), không phải chỉ chuỗi mà code hiện tại tự ghi ra. DB
     * prod có 1 row di sản dùng chính tả kiểu cũ — dùng {@code findByWorkspaceIdAndStatus} đơn lẻ ở
     * đây sẽ bỏ sót đúng row đó khỏi màn hình "task đã huỷ" của admin.
     */
    Page<Task> findByWorkspaceIdAndStatusIn(String workspaceId, Collection<String> statuses, Pageable pageable);

    long countByWorkspaceIdAndStatusIn(String workspaceId, Collection<String> statuses);

    // (findByStatusAndDeadlineBefore / findByStatusAndDeadlineBetween — the F04 E5 / F12 deadline finders, IN_PROGRESS only —
    // were replaced in status automation v2 W2 by TaskDeadlineSweepRepository: D1/E2, D2 and the 24h/1h reminders, gated by
    // switch C3 and claimed once per deadline in "TaskDeadlineMark".)

    // F1 rollover copy: task còn "sống" của workspace nguồn.
    List<Task> findByWorkspaceIdAndStatusNotInAndIsArchivedFalse(String workspaceId, Collection<String> excludedStatuses);

    // F2 hard-delete: TOÀN BỘ task của workspace, KHÔNG lọc isArchived — task đã huỷ/đã lưu trữ mới
    // chính là phần tồn đọng nhiều nhất lúc hard-delete, dùng findByWorkspaceIdWithFilters ở đây là
    // bỏ sót đúng tập cần dọn (query đó hardcode isArchived=false cho B4).
    List<Task> findByWorkspaceId(String workspaceId);

    /**
     * Round B (plan §4.6): every task of ONE payroll period, archived and cancelled included — the task export by period and
     * production analytics by period (each filters further in memory). Index {@code (workspaceId, payrollPeriodId)} (V80).
     */
    List<Task> findByWorkspaceIdAndPayrollPeriodId(String workspaceId, String payrollPeriodId);

    // F05 C1/C3: danh sách phiên chợ — LỌC TƯỜNG MINH workspaceId (C3: legacy có getWorkspacePrisma
    // scope sẵn theo workspace, bản Spring không có tương đương nên phải viết tay, thiếu là rò task
    // xuyên workspace). status = Đang đợi giao (không chỉ assigneeId null) vì row legacy có thể lệch
    // qua ON DELETE SET NULL của assigneeId (xem R5, F05 checklist) — thiếu điều kiện này thì 1 task
    // "Đang thực hiện" mồ côi assignee vẫn hiện trên chợ và claim được, kéo status lùi về "Nhận task".
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.assigneeId IS NULL " +
            "AND t.isArchived = false AND t.status = :status")
    Page<Task> findMarketplaceTasks(@Param("workspaceId") String workspaceId,
                                     @Param("status") String status,
                                     Pageable pageable);

    // ---- CAS thủ công (A4) — mọi update Task đi qua 1 trong 3 method dưới, KHÔNG dùng save() cho
    // update (chỉ dùng save()/insert cho tạo mới, lúc đó chưa có ai tranh version). clearAutomatically
    // = true để findById ngay sau trong cùng transaction đọc lại state mới, không phải cache cũ
    // (đúng khuôn WorkspaceInvitationRepository.casUpdateStatus, F03 C1). 0 row ⇒ TASK_VERSION_CONFLICT.
    //
    // @Transactional nằm ở ĐÂY chứ không chỉ ở service: query @Modifying bắt buộc phải chạy trong một
    // transaction ghi, mà E5 (TaskDeadlineScheduler) gọi casUpdateStatus từ một method @Scheduled không
    // có transaction nào — thiếu annotation này thì mọi lần cron chạy đều ném TransactionRequiredException,
    // bị chính try/catch per-task nuốt mất, và cron "chạy xanh" mà không đánh dấu quá hạn được row nào.
    // Propagation mặc định REQUIRED nên service đã @Transactional (D1/C1/C2) vẫn join transaction cũ như
    // trước, còn cron thì mỗi task 1 transaction riêng — đúng khuôn per-item của WorkspaceHardDeleteScheduler.

    // D1 (đổi status) / E1 (hoàn tất) / E2 (huỷ) / E3 (khôi phục) / E4 (reopen) — deadline/isArchived
    // là giá trị ĐÍCH tường minh do service tính theo TaskStatusCatalog (R3': null hoá deadline chỉ khi
    // vào Hoàn tất), không phải "giữ nguyên nếu null" — luôn truyền đủ, kể cả khi không đổi.
    // productLink cùng quy tắc: D1 (Bước 8 bước 4) là nơi editor "nộp bài" — service tính giá trị đích
    // (request nếu có, giữ nguyên task.getProductLink() nếu không) rồi luôn truyền đủ ở MỌI caller
    // (E3 khôi phục, cron E5) chứ không chỉ D1, đúng khuôn deadline/isArchived ở trên.
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.status = :status, t.deadline = :deadline, t.isArchived = :isArchived, " +
            "t.productLink = :productLink, t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion")
    int casUpdateStatus(@Param("id") String id,
                         @Param("status") String status,
                         @Param("deadline") LocalDateTime deadline,
                         @Param("isArchived") boolean isArchived,
                         @Param("productLink") String productLink,
                         @Param("expectedVersion") int expectedVersion);

    // C1 (assignTask) / C2 (thu hồi, gọi với assigneeId=null) — cùng lý do trên: service luôn tính
    // đủ giá trị đích, kể cả claimSource/claimedAt không đổi.
    // assignedById nằm trong câu này chứ không phải chỉ set lúc B1 tạo task: mọi notification của D1
    // (TASK_STARTED/TASK_DELIVERED) đều gated trên assignedById != null và dùng nó làm người nhận, nên
    // task được giao qua C1 mà không ghi lại "ai giao" là câm lặng toàn bộ vòng đời sau đó.
    // V101 (UX core-flow B4r, BE-REVIEW): a submit note belongs to the assignment it was written in — a NEW assignee does not
    // inherit the previous editor's note (nor read it as their own submission); re-assigning the same person keeps it.
    // SET expressions read the row as it was, so "t.assigneeId" below is the assignee before this update.
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.assigneeId = :assigneeId, t.status = :status, " +
            "t.claimSource = :claimSource, t.claimedAt = :claimedAt, t.assignedById = :assignedById, " +
            "t.submitNote = CASE WHEN t.assigneeId = :assigneeId THEN t.submitNote ELSE NULL END, " +
            "t.submitNoteAt = CASE WHEN t.assigneeId = :assigneeId THEN t.submitNoteAt ELSE NULL END, " +
            "t.submitNoteById = CASE WHEN t.assigneeId = :assigneeId THEN t.submitNoteById ELSE NULL END, " +
            "t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion")
    int casAssign(@Param("id") String id,
                  @Param("assigneeId") String assigneeId,
                  @Param("status") String status,
                  @Param("claimSource") ClaimSource claimSource,
                  @Param("claimedAt") LocalDateTime claimedAt,
                  @Param("assignedById") String assignedById,
                  @Param("expectedVersion") int expectedVersion);

    // C2 (unassignTask) — spec v2 R3'/R4: trả về hàng đợi là gỡ người nhận VÀ xoá hạn chót trong CÙNG câu ("Đang đợi giao"
    // không mang hạn: hạn là lời hứa của người vừa bị gỡ). Tách khỏi casAssign vì đích của thu hồi là bất biến — assignee,
    // claimedAt, assignedById, deadline đều null — cùng kiểu casReturn ghi cứng. isArchived trong WHERE: task đã huỷ giữ
    // người nhận để khôi phục; thu hồi nó sẽ để lại một row lưu trữ mà status không còn là "Đã huỷ", không đường nào chạm tới
    // (service chặn trước bằng TASK_ARCHIVED, đây là lớp thứ hai cho một lần huỷ chen ngang).
    // V101 (B4r, BE-REVIEW): the submit note leaves with the editor — a queued task is readable by every MEMBER of the pool
    // and by whoever takes it next, and the note is the removed editor's.
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.assigneeId = null, t.status = :status, t.deadline = null, " +
            "t.claimSource = :claimSource, t.claimedAt = null, t.assignedById = null, " +
            "t.submitNote = null, t.submitNoteAt = null, t.submitNoteById = null, " +
            "t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion AND t.isArchived = false")
    int casUnassign(@Param("id") String id,
                    @Param("status") String status,
                    @Param("claimSource") ClaimSource claimSource,
                    @Param("expectedVersion") int expectedVersion);

    // F05 A2 (claimTask, message #31 + loopText của alt ngay dưới nó): 5 điều kiện trong WHERE, không
    // phải 2 — version (CAS chuẩn) + assigneeId IS NULL + isArchived=false + status=Đang đợi giao +
    // EXISTS(Workspace.marketplaceOpen=true). Mỗi điều kiện đóng một cửa mà các cái khác không đóng:
    // version chặn double-claim đọc-cùng-version, assigneeId chặn task đã có người nhận (kể cả path
    // quên tăng version), isArchived chặn claim task đã huỷ (assigneeId null nhưng isArchived=true —
    // task Đã huỷ vẫn có thể mồ côi assignee), status chặn claim task đang ở status khác (row legacy
    // lệch qua ON DELETE SET NULL của assigneeId — R5). EXISTS(marketplaceOpen) (F05-F3, TOCTOU): service
    // đọc Workspace rồi mới gọi UPDATE này — 2 câu SQL riêng, không atomic — nên một PATCH
    // .../marketplace đóng chợ đúng lúc lọt vào giữa 2 câu đó vẫn cho claim đi qua nếu chỉ cậy vào lần
    // đọc ở service; điều kiện này bịt khe đó bằng cách đọc lại marketplaceOpen ngay trong câu UPDATE.
    // `w.status = ACTIVE` nằm trong cùng EXISTS (thêm 2026-08-21): service gọi loadActiveWorkspace ngay
    // trước UPDATE này nhưng đó cũng là read-then-write y hệt — soft-delete workspace chen vào đúng khe
    // đó vẫn cho claim commit. Một workspace "mở cửa phiên chợ" phải thoả CẢ HAI vế, nên 2 điều kiện
    // nằm chung một EXISTS thay vì để vế thứ hai lủng lẳng ở tầng service.
    // assignedById luôn ghi cứng NULL (A3): tự claim = không ai "giao" cả, không phải "tự giao cho
    // mình" (khác nghĩa, sẽ làm hỏng cột này với F13 · Payroll).
    // V101 (B4r, BE-REVIEW): the claimer starts with no submit note (any left on an unassigned task is someone else's).
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.assigneeId = :assigneeId, t.status = :status, " +
            "t.claimSource = :claimSource, t.claimedAt = :claimedAt, t.assignedById = null, " +
            "t.submitNote = null, t.submitNoteAt = null, t.submitNoteById = null, " +
            "t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion AND t.assigneeId IS NULL " +
            "AND t.isArchived = false AND t.status = :expectedStatus " +
            "AND EXISTS (SELECT 1 FROM Workspace w WHERE w.id = t.workspaceId " +
            "AND w.marketplaceOpen = true AND w.status = xyz.hustlytasker.tenant.entity.WorkspaceStatus.ACTIVE)")
    int casClaim(@Param("id") String id,
                 @Param("assigneeId") String assigneeId,
                 @Param("status") String status,
                 @Param("claimSource") ClaimSource claimSource,
                 @Param("claimedAt") LocalDateTime claimedAt,
                 @Param("expectedVersion") int expectedVersion,
                 @Param("expectedStatus") String expectedStatus);

    // F05 E1 (returnTask) — thay cho việc dùng lại casAssign như A4 từng chốt. casAssign chỉ có
    // `id + version` trong WHERE: đủ cho C2 (admin thu hồi, đã qua guard ADMIN) nhưng KHÔNG đủ cho
    // return, nơi chính editor lái được trạng thái task của mình trong lúc cửa sổ 10 phút còn mở.
    // Thiếu isArchived/status ở đây mở ra 2 đường hỏng dữ liệu, cả hai đều lọt qua đủ 3 guard của E1:
    //   1. Admin huỷ task xen giữa (status="Đã huỷ", isArchived=true, version+1); editor đọc lại
    //      version mới rồi return ⇒ row thành isArchived=true + status="Đang đợi giao". Row đó biến
    //      mất khỏi phiên chợ (findMarketplaceTasks lọc isArchived=false), biến mất khỏi
    //      getCancelledTasks (lọc status="Đã huỷ"), và restoreCancelledTask từ chối vì status không
    //      còn là "Đã huỷ" ⇒ task không còn đường nào chạm tới nữa.
    //   2. Editor claim → bắt đầu → nộp bài (productLink đã ghi) → return, tất cả trong 10 phút
    //      (TaskTransitionGuard.canTransition permissive, Revision không nằm trong TERMINAL/
    //      CLIENT_FACING nên editor tự đi được) ⇒ task quay lại chợ kèm sản phẩm hoàn chỉnh, người
    //      claim tiếp theo hoàn tất và ăn wageVND.
    // expectedAssigneeId cũng vào WHERE: A4 ghi chú "guard caller phải là assignee nằm NGOÀI CAS,
    // version tự lo hộ" — đúng nhưng mong manh; đưa vào đây thì CAS diễn đạt đủ ý định như casClaim.
    // expectedStatus luôn là "Nhận task" (ASSIGNED), KHÔNG nhận ASSIGNED_LEGACY: row legacy mang
    // "Đã nhận task" chỉ tồn tại từ hệ cũ nên claimedAt của nó luôn quá 10 phút, đã bị guard cửa sổ
    // chặn trước khi tới câu này — mở rộng ở đây chỉ thêm bề mặt chứ không cứu được row nào.
    // assigneeId/claimedAt/assignedById ghi cứng null: giá trị đích của return là bất biến, không có
    // biến thể nào để service tính — cùng kiểu casClaim ghi cứng assignedById = null.
    // deadline cũng ghi cứng null (spec v2 R3', như casUnassign): task về hàng đợi không mang hạn của người vừa trả.
    // V101 (B4r, BE-REVIEW): nor the submit note of the person who returned it (as casUnassign).
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.assigneeId = null, t.status = :status, t.deadline = null, " +
            "t.claimSource = :claimSource, t.claimedAt = null, t.assignedById = null, " +
            "t.submitNote = null, t.submitNoteAt = null, t.submitNoteById = null, " +
            "t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion AND t.assigneeId = :expectedAssigneeId " +
            "AND t.isArchived = false AND t.status = :expectedStatus")
    int casReturn(@Param("id") String id,
                  @Param("status") String status,
                  @Param("claimSource") ClaimSource claimSource,
                  @Param("expectedAssigneeId") String expectedAssigneeId,
                  @Param("expectedStatus") String expectedStatus,
                  @Param("expectedVersion") int expectedVersion);

    // V32 — file a task into a project folder (null = top level). Same CAS as every other task write.
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.projectFolderId = :folderId, t.updatedAt = CURRENT_TIMESTAMP, t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion")
    int casSetProjectFolder(@Param("id") String id,
                            @Param("folderId") String folderId,
                            @Param("expectedVersion") Integer expectedVersion);

    // ---- V80 · payroll period round A (KE-HOACH-KY-LUONG §4.4). "payrollPeriodId" is updatable=false on the entity: these
    // JPQL updates (and the INSERT at creation) are its only writers. ----

    /**
     * Move a task to another period — same CAS as {@link #casSetProjectFolder}. The caller (TaskServiceImpl.setPayrollPeriod)
     * has checked: ADMIN, workspace ACTIVE, write allowed, target OPEN in the task's workspace (1603/1604), source OPEN or
     * null (1604). Never clears the period (no {@code null} target once a task has one).
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.payrollPeriodId = :periodId, t.updatedAt = CURRENT_TIMESTAMP, t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion")
    int casSetPayrollPeriod(@Param("id") String id,
                            @Param("periodId") String periodId,
                            @Param("expectedVersion") Integer expectedVersion);

    // (Close's relabel of the unfinished tasks lives with the payroll side — PayrollPeriodItemRepository.moveTasksAtClose —
    // since what it keeps depends on the period's snapshot items.)

    /**
     * WorkspaceHardDeletedEvent (PayrollWorkspaceEventListener) — the tasks of a workspace being hard-deleted let go of their
     * periods so the periods can be deleted (FK RESTRICT): covers the tasks TaskEventListener could not delete (Rating FK)
     * and either listener order. Bookkeeping of a deletion, not an edit: no version bump.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Task t SET t.payrollPeriodId = null WHERE t.workspaceId = :workspaceId AND t.payrollPeriodId IS NOT NULL")
    int detachPayrollPeriodsByWorkspaceId(@Param("workspaceId") String workspaceId);

    /**
     * {@code pg_advisory_xact_lock_shared(hashtext(key))} — the task side of the period lock ({@code TaskPayrollPeriods}, key
     * {@code "payroll:period:" + id}): a task's period move or a status move into/out of Completed holds it in shared mode, so
     * it never interleaves with the exclusive lock of Lock/Unlock/Close ({@code PayrollPeriodRepository.acquireAdvisoryLock})
     * yet never waits on another task write. Released at commit/rollback.
     */
    @Query(value = "SELECT pg_advisory_xact_lock_shared(hashtext(:key))", nativeQuery = true)
    void holdPayrollPeriodLockShared(@Param("key") String key);

    /** Delete period (1609): the period still holds a task (archived ones included). */
    boolean existsByWorkspaceIdAndPayrollPeriodId(String workspaceId, String payrollPeriodId);

    /** "Tasks without a period" banner of the Salary page: how many tasks of the workspace have none (archived excluded). */
    long countByWorkspaceIdAndPayrollPeriodIdIsNullAndIsArchivedFalse(String workspaceId);

    /** The tasks of a workspace without a period (archived excluded), newest first — for the bulk "assign period" list. */
    List<Task> findByWorkspaceIdAndPayrollPeriodIdIsNullAndIsArchivedFalseOrderByCreatedAtDescIdDesc(String workspaceId);

    /**
     * Payroll period list (round A, payroll's PayrollPeriodServiceImpl): per period of the workspace — its tasks (archived
     * included), those in {@code completed} (pass {@code TaskStatusCatalog.SALARY_COMPLETED}) and their value. One GROUP BY for
     * the whole list; a period without tasks has no row.
     */
    @Query("SELECT t.payrollPeriodId AS payrollPeriodId, COUNT(t) AS taskCount, " +
            "SUM(CASE WHEN t.status IN :completed THEN 1 ELSE 0 END) AS completedCount, " +
            "COALESCE(SUM(CASE WHEN t.status IN :completed THEN t.value ELSE 0 END), 0) AS completedValue " +
            "FROM Task t WHERE t.workspaceId = :workspaceId AND t.payrollPeriodId IS NOT NULL GROUP BY t.payrollPeriodId")
    List<PeriodTaskStats> payrollPeriodTaskStats(@Param("workspaceId") String workspaceId,
                                                 @Param("completed") Collection<String> completed);

    interface PeriodTaskStats {
        String getPayrollPeriodId();

        Long getTaskCount();

        Long getCompletedCount();

        BigDecimal getCompletedValue();
    }

    // V32 — per folder: live tasks (not archived, not cancelled in either spelling) and the latest change among them.
    // Rows are [projectFolderId, count, max(updatedAt)]; an empty folder has no row.
    @Query("SELECT t.projectFolderId, count(t), max(t.updatedAt) FROM Task t " +
            "WHERE t.workspaceId = :workspaceId AND t.isArchived = false AND t.status NOT IN :cancelled " +
            "AND t.projectFolderId IN :folderIds GROUP BY t.projectFolderId")
    List<Object[]> projectFolderStats(@Param("workspaceId") String workspaceId,
                                      @Param("folderIds") java.util.Collection<String> folderIds,
                                      @Param("cancelled") java.util.Collection<String> cancelled);

    /** {@link #projectFolderStats} for an editor: counts and dates of their own tasks only. */
    @Query("SELECT t.projectFolderId, count(t), max(t.updatedAt) FROM Task t " +
            "WHERE t.workspaceId = :workspaceId AND t.isArchived = false AND t.status NOT IN :cancelled " +
            "AND t.assigneeId = :assigneeId AND t.projectFolderId IN :folderIds GROUP BY t.projectFolderId")
    List<Object[]> projectFolderStatsForAssignee(@Param("workspaceId") String workspaceId,
                                                 @Param("assigneeId") String assigneeId,
                                                 @Param("folderIds") java.util.Collection<String> folderIds,
                                                 @Param("cancelled") java.util.Collection<String> cancelled);

    /**
     * V108 (deadline time zones) — how the deadline written by {@link #casUpdateDetails} reads: all day or not, and the zone it
     * was set in. Called right after that version-checked write, in the same transaction (the row is already this caller's
     * version); no version step of its own. Kept out of the CAS so its long parameter list keeps its shape.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.deadlineAllDay = :allDay, t.deadlineTimeZone = :timeZone WHERE t.id = :id")
    int setDeadlineReading(@Param("id") String id, @Param("allDay") Boolean allDay, @Param("timeZone") String timeZone);

    // Sửa thông tin task (UpdateTaskRequest) — KHÔNG đụng status/assignee, 2 việc đó có CAS riêng ở
    // trên với guard riêng (D1/C1/C2). V76 (QA VQ-16): managerId — the picked Manager — is written HERE and only here after
    // create; the assignment CAS above (assign/unassign/claim/return) never name it, so they can't move it.
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.title = :title, t.deadline = :deadline, t.type = :type, " +
            "t.value = :value, t.jobPriceUSD = :jobPriceUSD, t.wageVND = :wageVND, " +
            "t.exchangeRate = :exchangeRate, t.profitVND = :profitVND, t.references = :references, " +
            "t.resources = :resources, " +
            "t.notesVi = :notesVi, t.notesEn = :notesEn, t.fileLink = :fileLink, " +
            "t.collectFilesLink = :collectFilesLink, t.managerId = :managerId, " +
            // V63: a dollar price set through this generic path replaces a price quoted in another currency. SET
            // reads the row's old values, so an unchanged jobPriceUSD keeps whatever currency the price was quoted in.
            "t.clientCurrency = CASE WHEN t.jobPriceUSD = :jobPriceUSD THEN t.clientCurrency ELSE 'USD' END, " +
            "t.clientPrice = CASE WHEN t.jobPriceUSD = :jobPriceUSD THEN t.clientPrice ELSE :jobPriceUSD END, " +
            // V64: likewise a dong wage set here replaces a pay agreed in another currency.
            "t.editorCurrency = CASE WHEN t.wageVND = :wageVND THEN t.editorCurrency ELSE 'VND' END, " +
            "t.editorAmount = CASE WHEN t.wageVND = :wageVND THEN t.editorAmount ELSE :wageVND END, " +
            "t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion")
    int casUpdateDetails(@Param("id") String id,
                          @Param("title") String title,
                          @Param("deadline") LocalDateTime deadline,
                          @Param("type") String type,
                          @Param("value") BigDecimal value,
                          @Param("jobPriceUSD") BigDecimal jobPriceUSD,
                          @Param("wageVND") BigDecimal wageVND,
                          @Param("exchangeRate") BigDecimal exchangeRate,
                          @Param("profitVND") BigDecimal profitVND,
                          @Param("references") String references,
                          @Param("resources") String resources,
                          @Param("notesVi") String notesVi,
                          @Param("notesEn") String notesEn,
                          @Param("fileLink") String fileLink,
                          @Param("collectFilesLink") String collectFilesLink,
                          @Param("managerId") String managerId,
                          @Param("expectedVersion") int expectedVersion);

    // Task Pricing (V63): the client price in its own currency, its US-dollar equivalent, the VND rate it was converted at,
    // and the editor's pay — value and wageVND both, since payroll counts value. Same CAS contract as casUpdateDetails.
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.clientCurrency = :clientCurrency, t.clientPrice = :clientPrice, " +
            "t.jobPriceUSD = :jobPriceUSD, t.exchangeRate = :exchangeRate, t.value = :editorVND, " +
            "t.wageVND = :editorVND, t.editorCurrency = :editorCurrency, t.editorAmount = :editorAmount, " +
            "t.profitVND = :profitVND, t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion")
    int casUpdatePricing(@Param("id") String id,
                         @Param("clientCurrency") String clientCurrency,
                         @Param("clientPrice") BigDecimal clientPrice,
                         @Param("editorCurrency") String editorCurrency,
                         @Param("editorAmount") BigDecimal editorAmount,
                         @Param("jobPriceUSD") BigDecimal jobPriceUSD,
                         @Param("exchangeRate") BigDecimal exchangeRate,
                         @Param("editorVND") BigDecimal editorVND,
                         @Param("profitVND") BigDecimal profitVND,
                         @Param("expectedVersion") int expectedVersion);

    // Spec v2 §9.4 (W3-A): the send itself — the client-review status, the "awaiting client" mark and the delivery link in
    // ONE CAS, so a task never sits at A5 without its mark (the F07 after-commit bridge wrote the mark in a second,
    // best-effort transaction, and V7's revoke keys off it). clientReviewedAt cleared: a re-send from A7 is a new round.
    // Deadline untouched (R3'). isArchived in the WHERE: a cancelled task is never sent (R9, AC21).
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Task t SET t.status = :status, t.clientReview = :clientReview, t.clientReviewedAt = null, " +
            "t.productLink = :productLink, t.productLinkSource = :productLinkSource, t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion AND t.isArchived = false")
    int casSendToClient(@Param("id") String id,
                        @Param("status") String status,
                        @Param("clientReview") String clientReview,
                        @Param("productLink") String productLink,
                        @Param("productLinkSource") xyz.hustlytasker.task.entity.ProductLinkSource productLinkSource,
                        @Param("expectedVersion") int expectedVersion);

    // Spec v2 §9.4 (V69): who wrote the delivery link a status move or a guided Submit just carried — a manager's typed link
    // survives the send, the editor's own submission does not. Called with the move, in its transaction; no version bump
    // (the move's own CAS is the R7 guard, and a lost CAS rolls this back with it).
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Task t SET t.productLinkSource = :source WHERE t.id = :id")
    int setProductLinkSource(@Param("id") String id,
                             @Param("source") xyz.hustlytasker.task.entity.ProductLinkSource source);

    // V101 (UX core-flow B4r): the note of a guided Submit / the editor's own delivery move — all three together, null to
    // clear (a Submit without a note). Same rules as setProductLinkSource above: called with the move, in its transaction;
    // no version bump (the move's own CAS is the R7 guard, and a lost CAS rolls this back with it); flush first (F17-1).
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Task t SET t.submitNote = :note, t.submitNoteAt = :at, t.submitNoteById = :byId WHERE t.id = :id")
    int setSubmitNote(@Param("id") String id,
                      @Param("note") String note,
                      @Param("at") LocalDateTime at,
                      @Param("byId") String byId);

    // F08 C6/C7 (msg#51/#54): khách quyết định trên /r/ ⇒ đóng dấu clientReview. KHÔNG dùng
    // casSendToClient ở trên: câu đó CAS theo version và ghi kèm status + productLink, đúng cho lượt gửi khách
    // nhưng sai cho F08 — khách không có productLink nào để ghi, và ghi null vào đó sẽ XOÁ link sản phẩm của task.
    //
    // Điều kiện guard nằm TRONG WHERE, đúng ngữ nghĩa `task.updateMany` của diagram (msg#54 ghi rõ
    // "guarded on isArchived + old status"): task đã lưu trữ hoặc đã kết thúc vòng đời (Hoàn tất/Đã
    // huỷ — cả hai chính tả, xem TaskStatusCatalog.TERMINAL) thì một quyết định của khách KHÔNG được
    // đụng vào nữa. Đây là "luật terminal" của F07 §4 áp cho đúng đường của F08.
    //
    // `clientReview IS DISTINCT FROM :clientReview` là bất biến (idempotency) mà listener backup C10
    // dựa vào: chạy lần hai với cùng giá trị ⇒ 0 dòng, không bơm thêm một nhịp version nào và không
    // đá vào CAS của bất kỳ ai khác. 0 dòng ở đây KHÔNG phải lỗi — caller chỉ log, không throw.
    //
    // UX core-flow BE-FU (CO-23): clientReviewedAt dates PORTAL decisions only (casApproveByClient /
    // casRequestChangesByClient write it). A /r/ decision that changes the mark clears it: left in place, an earlier portal
    // decision's time read as this decision's — the CHANGES banner printed an older round's portal note dated with the
    // portal Approve, the APPROVED banner the portal Request changes' date, and ClientDownloadRule took a /r/ APPROVED as a
    // portal approval at that older time (every cut ready by then downloadable, sibling outputs included). An unchanged
    // mark matches no row, so a portal decision's time stays with the mark it set.
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.clientReview = :clientReview, t.clientReviewedAt = null, t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.isArchived = false AND t.status NOT IN :terminalStatuses " +
            "AND t.clientReview IS DISTINCT FROM :clientReview")
    int settleGuestClientReview(@Param("id") String id,
                                 @Param("clientReview") String clientReview,
                                 @Param("terminalStatuses") java.util.Collection<String> terminalStatuses);

    // Spec v2 V7 (§9.1 step 4): a new cut while the client holds the link clears the client's mark — the status move is
    // the caller's own CAS + history row (TaskSyncServiceImpl.revokeClientLinkOnNewCut), never a bulk status write.
    // flushAutomatically: luật N22/F17-1 — bulk update có clearAutomatically phải flush trước.
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Task t SET t.clientReview = null, t.clientReviewedAt = null, t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.workspaceId = :workspaceId AND t.clientReview IN :liveClientReviews")
    int revokeClientExposure(@Param("id") String id,
                             @Param("workspaceId") String workspaceId,
                             @Param("liveClientReviews") java.util.Collection<String> liveClientReviews);

    // VX-R02 — the manual "client may download" grant: its three columns only, and a version bump (R7) so a concurrent
    // CAS writer still sees the row moved. Never an entity save: Task has no @Version, so save() is a full-row UPDATE with
    // no CAS that writes back a status / clientReview read before a concurrent move (V7, a manual move) — untracked.
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Task t SET t.clientDownloadGranted = :granted, t.clientDownloadGrantedAt = :grantedAt, " +
            "t.clientDownloadGrantedById = :grantedById, t.version = t.version + 1 WHERE t.id = :id")
    int setClientDownloadGrant(@Param("id") String id,
                               @Param("granted") boolean granted,
                               @Param("grantedAt") LocalDateTime grantedAt,
                               @Param("grantedById") String grantedById);

    // F09 C2 (msg#21) — khách duyệt deliverable qua portal. Spec v2 V8/§9.5/§16: CHỈ GHI NHẬN — status không đổi (task ở
    // A5 chờ admin xác nhận Hoàn tất, chốt lương là việc của admin), deadline không đụng. Câu này trước 2026-10-03 đẩy
    // thẳng A5 → Hoàn tất (khoá lương không cần admin). `expectedStatus` (A5) + isArchived trong WHERE: phòng thủ lớp thứ
    // hai sau guard của service, cùng tinh thần casClaim của F05.
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.clientReview = :clientReview, t.clientReviewedAt = :reviewedAt, " +
            "t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion AND t.isArchived = false " +
            "AND t.status = :expectedStatus")
    int casApproveByClient(@Param("id") String id,
                            @Param("clientReview") String clientReview,
                            @Param("reviewedAt") LocalDateTime reviewedAt,
                            @Param("expectedVersion") int expectedVersion,
                            @Param("expectedStatus") String expectedStatus);

    // F09 C3 (msg#30) — khách yêu cầu chỉnh sửa qua portal. Spec v2 V5/§9.3: service tính MỌI giá trị đích (status đích
    // có thể chính là status hiện tại — A6/A7, Hoàn tất, C2 tắt: chỉ lưu ghi chú), câu này chỉ ghi nguyên tử.
    // clientFeedback ghi kèm trong CÙNG câu — không có cửa sổ nào giữa "đổi status" và "ghi feedback". Deadline KHÔNG có
    // trong SET (R3': Revision và A6 giữ hạn; câu cũ xoá nó).
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.status = :status, t.clientReview = :clientReview, " +
            "t.clientFeedback = :clientFeedback, t.clientReviewedAt = :reviewedAt, t.version = t.version + 1 " +
            "WHERE t.id = :id AND t.version = :expectedVersion AND t.isArchived = false " +
            "AND t.status = :expectedStatus")
    int casRequestChangesByClient(@Param("id") String id,
                                   @Param("status") String status,
                                   @Param("clientReview") String clientReview,
                                   @Param("clientFeedback") String clientFeedback,
                                   @Param("reviewedAt") LocalDateTime reviewedAt,
                                   @Param("expectedVersion") int expectedVersion,
                                   @Param("expectedStatus") String expectedStatus);

    /**
     * F09 B7 (msg#9) — mọi Task mà một token client portal nhìn thấy.
     *
     * <p>Lọc theo <b>CẢ HAI</b> chiều của {@code ShareLinkScope}: {@code workspaceId} (msg#39 "period")
     * và {@code clientId} ("brand"). Chỉ lọc một chiều là đủ để rò dữ liệu — một client có thể có Task
     * nằm trong workspace của profile khác nếu dữ liệu legacy lệch, và ngược lại.
     *
     * <p><b>KHÔNG lọc {@code isArchived} ở đây, có chủ đích.</b> State diagram cho task đã huỷ hiện dưới
     * dạng "tombstone" — nhưng chỉ khi khách ĐÃ từng hành động. Luật đó là của tầng hiển thị
     * ({@code PortalDerive.isVisibleToClient}), không phải của câu query: nhét nó vào {@code WHERE} sẽ
     * chôn một quy tắc sản phẩm vào JPQL nơi không ai đọc lại.
     */
    @Query("SELECT t FROM Task t "
            + "WHERE t.workspaceId IN :workspaceIds AND t.clientId IN :clientIds "
            + "ORDER BY t.createdAt DESC")
    List<Task> findPortalTasksByWorkspaceIdIn(@Param("workspaceIds") java.util.Collection<String> workspaceIds,
                                              @Param("clientIds") java.util.Collection<Integer> clientIds);

    /**
     * F09 C1 {@code findScopedTask} (msg#17) — probe pattern IDOR y hệt {@code findByIdAndWorkspaceId}:
     * lọc CẢ HAI chiều của {@link xyz.hustlytasker.portal.service.ShareLinkScope} ngay trong WHERE, task
     * thật của client/workspace khác và một {@code taskId} ngẫu nhiên trả về cùng {@code Optional.empty()}.
     * Không lọc {@code isArchived} ở đây — cụm 2/3 tự kiểm archived qua CAS
     * (F09 C2/C3), đúng khuôn "luật sản phẩm không nhét vào WHERE của câu đọc" mà B7 đã đặt cho
     * {@code findPortalTasksByWorkspaceIdIn}.
     */
    Optional<Task> findByIdAndWorkspaceIdInAndClientIdIn(String id,
                                                          java.util.Collection<String> workspaceIds,
                                                          java.util.Collection<Integer> clientIds);

    /**
     * Trang Files của portal — bản nhiều-id của {@link #findByIdAndWorkspaceIdInAndClientIdIn}: trong {@code ids} (Task sinh
     * từ yêu cầu của khách), giữ lại id nào vẫn thuộc CẢ HAI chiều của {@code ShareLinkScope}. Chỉ trả id, không nạp entity.
     * Caller chặn tập rỗng trước khi gọi.
     */
    @Query("SELECT t.id FROM Task t "
            + "WHERE t.id IN :ids AND t.workspaceId IN :workspaceIds AND t.clientId IN :clientIds")
    List<String> findPortalTaskIdsByIdIn(@Param("ids") java.util.Collection<String> ids,
                                         @Param("workspaceIds") java.util.Collection<String> workspaceIds,
                                         @Param("clientIds") java.util.Collection<Integer> clientIds);

    /**
     * F13 msg#16/#17 — doanh thu ({@code SUM(value)}) theo {@code assigneeId} cho một cycle, dùng lại
     * cho CẢ HAI aggregate: {@code SALARY_COMPLETED} (msg#16, gọi với {@code Set.of(COMPLETED)}) và
     * {@code PENDING_PAY} (msg#17, cột "Lương chờ" spec v2 §4 — không còn Quá hạn) — hai tập hợp khác nhau, nên
     * caller phải tự chọn tập truyền vào, câu query không mã hoá ý nghĩa "hoàn tất" hay
     * "đang chờ". Aggregate ĐẦU TIÊN mà repository này từng mang.
     *
     * <p>KHÔNG lọc {@code isArchived} — không message nào của F13 nhắc tới archived, và loại nó ra
     * khỏi doanh thu đã hoàn tất/đang chờ sẽ là một luật nghiệp vụ tự bịa, không phải điều diagram vẽ.
     *
     * <p>{@code taskCount} đi kèm trong CÙNG câu query (không phải round-trip riêng) — Giai đoạn C dùng
     * nó làm {@code MonthlyRank.totalTasks} khi gọi với {@code SALARY_COMPLETED}; caller cho msg#17
     * (pending) đơn giản bỏ qua field này.
     */
    @Query("SELECT t.assigneeId AS assigneeId, COALESCE(SUM(t.value), 0) AS totalValue, COUNT(t) AS taskCount " +
            "FROM Task t WHERE t.workspaceId = :workspaceId AND t.assigneeId IS NOT NULL " +
            "AND t.status IN :statuses GROUP BY t.assigneeId")
    List<AssigneeRevenueProjection> sumValueByAssigneeIdForStatuses(@Param("workspaceId") String workspaceId,
                                                                     @Param("statuses") Collection<String> statuses);

    // Round B (2026-10-13): the payout-by-currency aggregates (`sumPayByAssigneeIdAndCurrencyForStatuses[InPeriod]` and their
    // `AssigneePayByCurrencyProjection`, V65) are gone — no caller since Q4=B (pay = VND ÷ the rate of the payment day).

    // ---- V80 · payroll period round A: the aggregate above, for ONE period. Round B: analytics / leaderboard read this one
    // for a period; the workspace-wide one above stays for their whole-workspace scope (`periodId=all`, or a workspace that
    // has no period yet — PayrollPeriodQuery.reportScope). ----

    /** {@link #sumValueByAssigneeIdForStatuses} restricted to {@code payrollPeriodId} (live figures of an OPEN period). */
    @Query("SELECT t.assigneeId AS assigneeId, COALESCE(SUM(t.value), 0) AS totalValue, COUNT(t) AS taskCount " +
            "FROM Task t WHERE t.workspaceId = :workspaceId AND t.payrollPeriodId = :payrollPeriodId " +
            "AND t.assigneeId IS NOT NULL AND t.status IN :statuses GROUP BY t.assigneeId")
    List<AssigneeRevenueProjection> sumValueByAssigneeIdForStatusesInPeriod(@Param("workspaceId") String workspaceId,
                                                                           @Param("payrollPeriodId") String payrollPeriodId,
                                                                           @Param("statuses") Collection<String> statuses);

    /**
     * Lock (plan §4.5): the tasks to snapshot into {@code PayrollPeriodItem} — every task of the period in {@code statuses}
     * (pass {@code TaskStatusCatalog.SALARY_COMPLETED}) with an editor, archived ones included (the set the payroll sums
     * above count, and the set V82 rebuilt for legacy periods). Raw keys only: the payroll side resolves client and
     * Sub-folder names itself. Ordered for a deterministic snapshot.
     */
    @Query("SELECT t.id AS id, t.assigneeId AS assigneeId, t.value AS value, t.editorCurrency AS editorCurrency, " +
            "t.editorAmount AS editorAmount, t.title AS title, t.clientId AS clientId, t.projectFolderId AS projectFolderId, " +
            "t.completedAt AS completedAt FROM Task t WHERE t.workspaceId = :workspaceId " +
            "AND t.payrollPeriodId = :payrollPeriodId AND t.assigneeId IS NOT NULL AND t.status IN :statuses " +
            "ORDER BY t.assigneeId, t.id")
    List<PayrollSnapshotRow> findPayrollSnapshotRows(@Param("workspaceId") String workspaceId,
                                                     @Param("payrollPeriodId") String payrollPeriodId,
                                                     @Param("statuses") Collection<String> statuses);

    /**
     * F14 msg#8 — gom task chưa bill trên toàn client family (root + sub-client, resolved bởi
     * {@code client.repository.ClientRepository.findPortalScope} phía {@code finance}) trong MỘT
     * workspace. Thêm trực tiếp vào file này thay vì viết query riêng ở {@code finance}, đúng tiền lệ F13
     * msg#16/#17 thêm aggregate cho một feature khác không sở hữu {@code Task}.
     *
     * <p>{@code InvoiceTaskStatus.UNBILLED} truyền qua SpEL {@code :#{T(...)...}} (bind như tham số THẬT),
     * KHÔNG nhúng literal enum đủ tên lớp thẳng vào text JPQL — bản gốc nhúng literal đã vỡ thật trên
     * Postgres: Hibernate dịch literal enum embedded trong JPQL thành cast {@code ?::invoicetaskstatus}
     * (chữ thường, không quote), trong khi kiểu enum thật trên DB được tạo
     * {@code CREATE TYPE public."InvoiceTaskStatus"} (chữ hoa, quoted, case-sensitive) —
     * {@code ERROR: type "invoicetaskstatus" does not exist}. Bind qua tham số (SpEL hoặc {@code :param}
     * thường) đi đúng đường {@code PGobject} giữ nguyên case, không qua bước dịch literal vỡ này. Phát
     * hiện bởi {@code FinanceInvoiceCreateRaceIntegrationTest}/{@code FinanceVoidInvoiceRaceIntegrationTest}/
     * {@code FinanceUnbilledTaskFamilyScopeIntegrationTest} (Giai đoạn D, chạy thật trên Postgres) — Giai
     * đoạn C không chạy được các test Testcontainers vì Docker không sẵn sàng lúc đó nên bug này lọt qua.
     */
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.clientId IN :clientIds "
            + "AND t.invoiceStatus = :#{T(xyz.hustlytasker.task.entity.InvoiceTaskStatus).UNBILLED} AND " + BILLABLE_TASK)
    List<Task> findUnbilledTasksByWorkspaceIdAndClientIdIn(@Param("workspaceId") String workspaceId,
                                                            @Param("clientIds") Collection<Integer> clientIds);

    /**
     * Payroll period round B (KE-HOACH-KY-LUONG §4.6) — {@link #findUnbilledTasksByWorkspaceIdAndClientIdIn} (same family
     * scope, same {@link #BILLABLE_TASK} rule) restricted to ONE period ({@code withoutPeriod = false}, {@code periodId} = its
     * id) or to the tasks WITHOUT a period ({@code withoutPeriod = true}; pass {@code periodId = ""}, a sentinel no id
     * matches). {@code GET …/finance/unbilled-tasks?periodId=} without the parameter keeps using the query above.
     */
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.clientId IN :clientIds "
            + "AND t.invoiceStatus = :#{T(xyz.hustlytasker.task.entity.InvoiceTaskStatus).UNBILLED} AND " + BILLABLE_TASK
            + " AND ((:withoutPeriod = true AND t.payrollPeriodId IS NULL) "
            + "OR (:withoutPeriod = false AND t.payrollPeriodId = :periodId))")
    List<Task> findUnbilledTasksInPeriodByWorkspaceIdAndClientIdIn(@Param("workspaceId") String workspaceId,
                                                                   @Param("clientIds") Collection<Integer> clientIds,
                                                                   @Param("withoutPeriod") boolean withoutPeriod,
                                                                   @Param("periodId") String periodId);

    /**
     * F14 msg#19 — pre-check TRƯỚC khi mở transaction claim: đếm trong tập {@code taskIds} admin đã chọn
     * bao nhiêu dòng ĐÃ {@code INVOICED} rồi. {@code billedCount > 0} ném lỗi "already invoiced" trước cả
     * khi chạm transaction — cùng hình dạng msg#14 fast-path của F13 ({@code PayrollLockRepository}),
     * khác với race guard thật (msg#23-25 ngay dưới) chạy TRONG transaction.
     */
    long countByIdInAndInvoiceStatus(Collection<String> ids, InvoiceTaskStatus status);

    /**
     * QA R3 VQ-06 — THE billable predicate, the ONE place the rule lives (JPQL over alias {@code t}): a task is billed only
     * while it is not archived and not cancelled ({@code TaskStatusCatalog.CANCELLED}/{@code CANCELLED_LEGACY}, both
     * spellings). Used by the unbilled list ({@link #findUnbilledTasksByWorkspaceIdAndClientIdIn}), the preview/create
     * pre-check ({@link #countNotBillableByIdInAndWorkspaceId}) and the atomic claim ({@link #claimUnbilledTasksForInvoice}),
     * so what the list hides, the preview refuses and the last write refuses too. Status is NOT otherwise restricted (a task
     * In progress is billable, as before — product decision pending). A compile-time constant built from the catalogue's
     * constants, so it can sit inside {@code @Query}.
     */
    String BILLABLE_TASK = "(t.isArchived = false AND t.status NOT IN ('"
            + xyz.hustlytasker.task.util.TaskStatusCatalog.CANCELLED + "', '"
            + xyz.hustlytasker.task.util.TaskStatusCatalog.CANCELLED_LEGACY + "'))";

    /**
     * QA R3 VQ-06 — how many of {@code ids} (in this workspace) are NOT billable ({@link #BILLABLE_TASK} negated): the
     * preview and create refuse the whole selection when this is above 0, before anything is written.
     */
    @Query("SELECT COUNT(t) FROM Task t WHERE t.id IN :ids AND t.workspaceId = :workspaceId AND NOT " + BILLABLE_TASK)
    long countNotBillableByIdInAndWorkspaceId(@Param("ids") Collection<String> ids,
                                              @Param("workspaceId") String workspaceId);

    /**
     * F14 D8 {@code calculateInvoicePreview} — load task theo {@code taskIds} admin chọn, CHỈ trong workspace của
     * đường dẫn. Audit 2026-09-12: bản cũ dùng {@code findAllById} trần nên admin của bất kỳ workspace nào đọc được
     * tiêu đề + giá task của tenant khác chỉ bằng id. Id lọt ra ngoài workspace đơn giản là không có trong kết quả —
     * caller so số lượng để trả "không tìm thấy".
     */
    List<Task> findAllByIdInAndWorkspaceId(Collection<String> ids, String workspaceId);

    /**
     * F14 msg#23 — claim nguyên tử {@code UNBILLED -> INVOICED} + gán {@code invoiceId}, chỉ những task
     * ĐANG {@code UNBILLED}. Số dòng trả về LÀ race guard msg#24-25: {@code claimed != taskIds.size()}
     * nghĩa là một invoice khác đã claim mất một phần tập này giữa lúc msg#19 pre-check chạy và transaction
     * này mở — cùng khuôn optimistic re-check {@code PayrollCalculationRaceLost} (F13 msg#22), KHÔNG advisory
     * lock (không có một tài nguyên serialize duy nhất ở đây, chỉ là set-membership race — xem checklist
     * Giai đoạn C).
     *
     * <p>{@code workspaceId} trong {@code WHERE} là phòng thủ tầng thứ hai (task đã qua validate cùng
     * workspace ở msg#8) — bắt buộc phải có để {@code WorkspaceScopedRepositoryTest} chấp nhận, vì
     * {@code IN :taskIds} không phải khoá chính đơn dòng như {@code casUpdateStatus}'s {@code id = :id}
     * nên không được miễn tự động.
     *
     * <p><b>{@code flushAutomatically = true}, KHÔNG {@code clearAutomatically}</b> — đúng bài học
     * {@code NotificationRepository.claimForEmail} (F12 Giai đoạn C) đã ghi lại: câu này chạm bảng
     * {@code Task}, nhưng {@code InvoiceServiceImpl.createInvoiceRecord} gọi nó ngay sau
     * {@code invoiceRepository.save(invoice)} — một INSERT {@code Invoice} còn CHƯA flush vì Hibernate chỉ
     * tự flush theo "query space" trùng bảng, mà {@code Invoice} khác {@code Task}. Không ép flush thì câu
     * UPDATE này chạy trước khi hàng {@code Invoice} tồn tại thật trên DB, và {@code t.invoiceId = :invoiceId}
     * vỡ {@code Task_invoiceId_fkey} — vỡ thật, bắt bởi {@code FinanceInvoiceCreateRaceIntegrationTest}/
     * {@code FinanceDepositClampRaceIntegrationTest} (Giai đoạn D, Docker thật) sau khi Giai đoạn C không
     * chạy được các test này. {@code clearAutomatically} không giải quyết được vấn đề (nó dọn SAU khi câu
     * này chạy, không phải TRƯỚC) mà còn âm thầm huỷ action queue nếu có persist khác chưa flush.
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Task t SET t.invoiceStatus = :#{T(xyz.hustlytasker.task.entity.InvoiceTaskStatus).INVOICED}, "
            + "t.invoiceId = :invoiceId WHERE t.id IN :taskIds AND t.workspaceId = :workspaceId "
            + "AND t.invoiceStatus = :#{T(xyz.hustlytasker.task.entity.InvoiceTaskStatus).UNBILLED} AND " + BILLABLE_TASK)
    int claimUnbilledTasksForInvoice(@Param("taskIds") Collection<String> taskIds,
                                      @Param("workspaceId") String workspaceId,
                                      @Param("invoiceId") String invoiceId);

    /**
     * Payroll period round B (plan §4.6, 1608) — {@link #claimUnbilledTasksForInvoice} for an invoice OF A PERIOD: a task is
     * claimed only while it is still in {@code payrollPeriodId}. The period rule therefore sits in the last write too, like
     * the billable rule: a task moved to another period between the pre-check and this UPDATE (or an id that never was in
     * the period, sent straight to create) is not claimed, the count falls short and the caller rolls the invoice back. Same
     * flush / no-clear contract as the query above.
     */
    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Task t SET t.invoiceStatus = :#{T(xyz.hustlytasker.task.entity.InvoiceTaskStatus).INVOICED}, "
            + "t.invoiceId = :invoiceId WHERE t.id IN :taskIds AND t.workspaceId = :workspaceId "
            + "AND t.invoiceStatus = :#{T(xyz.hustlytasker.task.entity.InvoiceTaskStatus).UNBILLED} AND " + BILLABLE_TASK
            + " AND t.payrollPeriodId = :payrollPeriodId")
    int claimUnbilledTasksForInvoiceInPeriod(@Param("taskIds") Collection<String> taskIds,
                                             @Param("workspaceId") String workspaceId,
                                             @Param("invoiceId") String invoiceId,
                                             @Param("payrollPeriodId") String payrollPeriodId);

    /**
     * Payroll period round B (1608 {@code FINANCE_TASK_PERIOD_MISMATCH}) — how many of {@code ids} (in this workspace) are
     * NOT in {@code payrollPeriodId}: in another period or in none. The preview and create refuse the selection when this is
     * above 0; create asks again when {@link #claimUnbilledTasksForInvoiceInPeriod} fell short, to name the cause.
     */
    @Query("SELECT COUNT(t) FROM Task t WHERE t.id IN :ids AND t.workspaceId = :workspaceId "
            + "AND (t.payrollPeriodId IS NULL OR t.payrollPeriodId <> :payrollPeriodId)")
    long countOutsidePayrollPeriodByIdInAndWorkspaceId(@Param("ids") Collection<String> ids,
                                                       @Param("workspaceId") String workspaceId,
                                                       @Param("payrollPeriodId") String payrollPeriodId);

    /**
     * F14 Giai đoạn C — {@code voidInvoice} (§4 state diagram: "task trở về UNBILLED"), nghịch đảo
     * {@link #claimUnbilledTasksForInvoice}. Xoá luôn {@code invoiceId} (không giữ lại tham chiếu tới một
     * invoice đã VOID) chứ không chỉ đổi status — một {@code invoiceId} trỏ tới hoá đơn đã huỷ mà vẫn còn
     * trên task là một dấu vết gây nhầm, và không method nào cần đọc nó sau khi task đã UNBILLED trở lại.
     * Lọc {@code invoiceStatus = INVOICED} để không đụng task vốn dĩ đã UNBILLED vì lý do khác.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.invoiceStatus = :#{T(xyz.hustlytasker.task.entity.InvoiceTaskStatus).UNBILLED}, "
            + "t.invoiceId = null WHERE t.invoiceId = :invoiceId AND t.workspaceId = :workspaceId "
            + "AND t.invoiceStatus = :#{T(xyz.hustlytasker.task.entity.InvoiceTaskStatus).INVOICED}")
    int reverseInvoicedTasksForInvoice(@Param("invoiceId") String invoiceId, @Param("workspaceId") String workspaceId);

    /**
     * P4 {@code E1} — số task {@code Hoàn tất}/{@code Revision} của MỘT người trong MỘT workspace,
     * đúng {@code task.count({ assigneeId, status: { in } })} của {@code getUserPerformanceScore}.
     *
     * <p>Tập trạng thái do caller truyền vào ({@code TaskStatusCatalog.ANALYTICS_COMPLETED_STATUSES}),
     * cùng kỷ luật {@link #sumValueByAssigneeIdForStatuses}: câu query không mã hoá ý nghĩa "hoàn
     * tất", vì ba màn hình dùng ba hằng số riêng dù giá trị hôm nay trùng nhau ({@code P4-12}).
     */
    long countByWorkspaceIdAndAssigneeIdAndStatusIn(String workspaceId, String assigneeId,
                                                     Collection<String> statuses);

    /** Round B (plan §4.6): {@link #countByWorkspaceIdAndAssigneeIdAndStatusIn} for ONE payroll period (the report's period). */
    long countByWorkspaceIdAndAssigneeIdAndPayrollPeriodIdAndStatusIn(String workspaceId, String assigneeId,
                                                                      String payrollPeriodId, Collection<String> statuses);

    // Round A2 (owner Q3, 2026-10-12): `findByWorkspaceIdAndIdIn` + `TaskRefProjection` (task refs of the analytics "Hồ sơ vi
    // phạm" screen, P4 E1) are gone with error logs.

    /**
     * AF F6 {@code last-task-note} (D-AF-26) — task có ghi chú của một client trong các workspace caller đọc được (service tính tập
     * {@code workspaceIds}). Sắp {@code createdAt} rồi {@code id} giảm dần, KHÔNG {@code updatedAt}: mọi lần sửa task là JPQL CAS nên
     * {@code updatedAt} đứng yên sau lúc tạo (AF-20, {@code OPEN_ITEMS} N58). Caller lấy trang 1 phần tử.
     */
    @Query("SELECT t FROM Task t WHERE t.workspaceId IN :workspaceIds AND t.clientId = :clientId AND t.isArchived = false "
            + "AND t.notesVi IS NOT NULL AND TRIM(t.notesVi) <> '' ORDER BY t.createdAt DESC, t.id DESC")
    List<Task> findNotedTasksByWorkspaceIdInAndClientId(@Param("workspaceIds") Collection<String> workspaceIds,
                                                        @Param("clientId") Integer clientId,
                                                        Pageable pageable);

    /**
     * AF F6 {@code assignee-suggestion} (D-AF-27) — số task MỞ của từng ứng viên trong một workspace, một query gom nhóm. "Mở" =
     * {@code isArchived = false} và status ngoài {@code closedStatuses} (caller truyền {@code TaskStatusCatalog.TERMINAL}). Ứng viên
     * không có dòng nào ⇒ 0 task mở.
     */
    @Query("SELECT t.assigneeId AS assigneeId, COUNT(t) AS openTasks FROM Task t WHERE t.workspaceId = :workspaceId "
            + "AND t.assigneeId IN :assigneeIds AND t.isArchived = false AND t.status NOT IN :closedStatuses "
            + "GROUP BY t.assigneeId")
    List<AssigneeOpenTaskCount> countOpenTasksByWorkspaceIdAndAssigneeIdIn(@Param("workspaceId") String workspaceId,
                                                                          @Param("assigneeIds") Collection<String> assigneeIds,
                                                                          @Param("closedStatuses") Collection<String> closedStatuses);

    interface AssigneeOpenTaskCount {
        String getAssigneeId();

        Long getOpenTasks();
    }

    interface AssigneeRevenueProjection {
        String getAssigneeId();

        BigDecimal getTotalValue();

        Long getTaskCount();
    }

    /** V80 — {@link #findPayrollSnapshotRows}: one task as the Lock snapshot needs it. */
    interface PayrollSnapshotRow {
        String getId();

        String getAssigneeId();

        BigDecimal getValue();

        String getEditorCurrency();

        BigDecimal getEditorAmount();

        String getTitle();

        Integer getClientId();

        String getProjectFolderId();

        LocalDateTime getCompletedAt();
    }

    /**
     * VX-D26: saves a DOCUMENT task's text only if nobody saved since {@code baseVersion} was read — 0 rows means a
     * conflict (or a task that isn't a document). Its own counter: the task's {@code version} is left alone, so typing
     * never turns someone's pending status change into a version conflict.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE Task t SET t.document = :document, t.documentVersion = t.documentVersion + 1, " +
            "t.documentUpdatedAt = :now, t.documentUpdatedById = :userId " +
            "WHERE t.id = :id AND t.kind = xyz.hustlytasker.task.entity.TaskKind.DOCUMENT " +
            "AND t.documentVersion = :baseVersion")
    int casSaveDocument(@Param("id") String id,
                        @Param("baseVersion") int baseVersion,
                        @Param("document") String document,
                        @Param("userId") String userId,
                        @Param("now") LocalDateTime now);

    // ---- Video review R2 (SPEC.md §3.2): the ONE scope predicate (ResolvedViewScope) every Workload / Calendar / Analytics
    // read applies in SQL — the caller's effective scope ∩ the project / subfolder being viewed. Sentinels: an any* flag set
    // goes with a never-matching value ([-1], "") so `IN` and `=` stay valid. ----

    /**
     * {@link #sumValueByAssigneeIdForStatuses} (and its period variant) inside a resolved view scope: per assignee, the sum
     * of {@code value} and the count of tasks in {@code statuses}. Workload, the leaderboard and a person's performance.
     */
    @Query("SELECT t.assigneeId AS assigneeId, COALESCE(SUM(t.value), 0) AS totalValue, COUNT(t) AS taskCount " +
            "FROM Task t WHERE t.workspaceId = :workspaceId AND t.assigneeId IS NOT NULL AND t.status IN :statuses " +
            "AND (:anyPeriod = true OR t.payrollPeriodId = :periodId) " +
            "AND (:anyClient = true OR t.clientId IN :clientIds) " +
            "AND (:anyOwner = true OR t.assigneeId = :ownUserId) " +
            "AND (:anyFolder = true OR t.projectFolderId = :projectFolderId) " +
            "GROUP BY t.assigneeId")
    List<AssigneeRevenueProjection> sumValueByAssigneeInScope(@Param("workspaceId") String workspaceId,
                                                             @Param("statuses") Collection<String> statuses,
                                                             @Param("anyPeriod") boolean anyPeriod,
                                                             @Param("periodId") String periodId,
                                                             @Param("anyClient") boolean anyClient,
                                                             @Param("clientIds") Collection<Integer> clientIds,
                                                             @Param("anyOwner") boolean anyOwner,
                                                             @Param("ownUserId") String ownUserId,
                                                             @Param("anyFolder") boolean anyFolder,
                                                             @Param("projectFolderId") String projectFolderId);

    /**
     * Production analytics: the live (not archived, not cancelled) tasks of a resolved view scope, optionally one period
     * and one assignee. The date window is applied by the service on this already-scoped set.
     */
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND t.status NOT IN :excludedStatuses " +
            "AND (:anyPeriod = true OR t.payrollPeriodId = :periodId) " +
            "AND (:anyAssignee = true OR t.assigneeId = :assigneeId) " +
            "AND (:anyClient = true OR t.clientId IN :clientIds) " +
            "AND (:anyOwner = true OR t.assigneeId = :ownUserId) " +
            "AND (:anyFolder = true OR t.projectFolderId = :projectFolderId) " + TRASHED_PROJECT_EXCLUDED)
    List<Task> findForScopedReport(@Param("workspaceId") String workspaceId,
                                   @Param("excludedStatuses") Collection<String> excludedStatuses,
                                   @Param("anyPeriod") boolean anyPeriod,
                                   @Param("periodId") String periodId,
                                   @Param("anyAssignee") boolean anyAssignee,
                                   @Param("assigneeId") String assigneeId,
                                   @Param("anyClient") boolean anyClient,
                                   @Param("clientIds") Collection<Integer> clientIds,
                                   @Param("anyOwner") boolean anyOwner,
                                   @Param("ownUserId") String ownUserId,
                                   @Param("anyFolder") boolean anyFolder,
                                   @Param("projectFolderId") String projectFolderId);

    /**
     * The Calendar view: live tasks with a deadline inside a resolved view scope, optionally a deadline window, a set of
     * assignees and one period. Newest deadline first; the caller pages one row past its cap to know it truncated.
     */
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false AND t.deadline IS NOT NULL " +
            "AND t.status NOT IN :excludedStatuses " +
            "AND (:anyFrom = true OR t.deadline >= :from) " +
            "AND (:anyTo = true OR t.deadline < :to) " +
            "AND (:anyAssignee = true OR t.assigneeId IN :assigneeIds) " +
            "AND (:anyPeriod = true OR t.payrollPeriodId = :periodId) " +
            "AND (:anyClient = true OR t.clientId IN :clientIds) " +
            "AND (:anyOwner = true OR t.assigneeId = :ownUserId) " +
            "AND (:anyFolder = true OR t.projectFolderId = :projectFolderId) " + TRASHED_PROJECT_EXCLUDED +
            " ORDER BY t.deadline DESC, t.id ASC")
    List<Task> findForCalendar(@Param("workspaceId") String workspaceId,
                               @Param("excludedStatuses") Collection<String> excludedStatuses,
                               @Param("anyFrom") boolean anyFrom,
                               @Param("from") LocalDateTime from,
                               @Param("anyTo") boolean anyTo,
                               @Param("to") LocalDateTime to,
                               @Param("anyAssignee") boolean anyAssignee,
                               @Param("assigneeIds") Collection<String> assigneeIds,
                               @Param("anyPeriod") boolean anyPeriod,
                               @Param("periodId") String periodId,
                               @Param("anyClient") boolean anyClient,
                               @Param("clientIds") Collection<Integer> clientIds,
                               @Param("anyOwner") boolean anyOwner,
                               @Param("ownUserId") String ownUserId,
                               @Param("anyFolder") boolean anyFolder,
                               @Param("projectFolderId") String projectFolderId,
                               Pageable pageable);
}
