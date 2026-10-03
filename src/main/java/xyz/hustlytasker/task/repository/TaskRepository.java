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

    // Probe pattern IDOR: lọc workspaceId ngay trong WHERE, task thật khác workspace và id ngẫu
    // nhiên trả về cùng Optional.empty() — không cần check quyền sở hữu riêng ở service.
    Optional<Task> findByIdAndWorkspaceId(String id, String workspaceId);

    // B4 danh sách: status/assigneeId đều optional (COALESCE-style null-check ngay trong JPQL thay
    // vì viết 4 derived method riêng cho từng tổ hợp filter).
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND (:status IS NULL OR t.status = :status) " +
            "AND (:assigneeId IS NULL OR t.assigneeId = :assigneeId)")
    Page<Task> findByWorkspaceIdWithFilters(@Param("workspaceId") String workspaceId,
                                             @Param("status") String status,
                                             @Param("assigneeId") String assigneeId,
                                             Pageable pageable);

    // BG7 D1 (search_tasks của MCP): chỉ tìm theo title, cùng luật "bỏ task lưu trữ" của danh sách trên. {@code pattern} do service
    // dựng sẵn (đã hạ chữ thường, đã escape {@code \ % _}) — {@code ESCAPE '\'} ở đây là nửa còn lại của hợp đồng đó.
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND lower(t.title) LIKE :pattern ESCAPE '\\'")
    Page<Task> searchByTitle(@Param("workspaceId") String workspaceId, @Param("pattern") String pattern, Pageable pageable);

    /** {@link #searchByTitle} for an editor: only the tasks assigned to them. */
    @Query("SELECT t FROM Task t WHERE t.workspaceId = :workspaceId AND t.isArchived = false " +
            "AND t.assigneeId = :assigneeId AND lower(t.title) LIKE :pattern ESCAPE '\\'")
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
            "AND (:anyKind = true OR t.kind IN :kinds)")
    Page<Task> findForTaskList(@Param("workspaceId") String workspaceId,
                               @Param("status") String status,
                               @Param("anyClient") boolean anyClient,
                               @Param("clientIds") Collection<Integer> clientIds,
                               @Param("anyAssignee") boolean anyAssignee,
                               @Param("assigneeIds") Collection<String> assigneeIds,
                               @Param("unassigned") boolean unassigned,
                               @Param("anyKind") boolean anyKind,
                               @Param("kinds") Collection<TaskKind> kinds,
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

    // E5 cron: whitelist OVERDUE_ELIGIBLE lọc ở service sau khi load, không lọc trong query này —
    // để tránh cron biết trước tập trạng thái Review (A2-A7) thuộc module khác.
    @CrossWorkspaceQuery("E5 cron quét task quá hạn trên TOÀN hệ thống, không phải 1 workspace — " +
            "job nội bộ, không có caller ngoài để rò dữ liệu cho.")
    List<Task> findByStatusAndDeadlineBefore(String status, LocalDateTime now);

    /**
     * F12 msg#4 — cửa sổ "sắp tới hạn": deadline nằm giữa BÂY GIỜ và ngưỡng cảnh báo.
     *
     * <p>Cận dưới là {@code now} chứ không phải mở: task đã quá hạn thuộc về
     * {@link #findByStatusAndDeadlineBefore} ngay phía trên, và lượt quét quá hạn chạy TRƯỚC trong cùng
     * một method {@code @Scheduled} nên chúng đã rời khỏi {@code IN_PROGRESS} trước khi câu này chạy.
     * Không có dedup ở tầng query — nó nằm ở {@code existsByUserIdAndTaskIdAndType} của
     * {@code NotificationRepository}, vì thứ cần dedup là THÔNG BÁO, không phải TASK.
     */
    @CrossWorkspaceQuery("F12 cron quét task SẮP tới hạn trên TOÀN hệ thống, cùng lý do và cùng khuôn " +
            "findByStatusAndDeadlineBefore ngay trên: một lượt quét theo lịch không có 'workspace hiện " +
            "tại' nào để lọc, và kết quả không đi ra ngoài qua response nào — nó chỉ sinh thông báo cho " +
            "đúng assignee của từng task.")
    List<Task> findByStatusAndDeadlineBetween(String status, LocalDateTime from, LocalDateTime to);

    // F1 rollover copy: task còn "sống" của workspace nguồn.
    List<Task> findByWorkspaceIdAndStatusNotInAndIsArchivedFalse(String workspaceId, Collection<String> excludedStatuses);

    // F2 hard-delete: TOÀN BỘ task của workspace, KHÔNG lọc isArchived — task đã huỷ/đã lưu trữ mới
    // chính là phần tồn đọng nhiều nhất lúc hard-delete, dùng findByWorkspaceIdWithFilters ở đây là
    // bỏ sót đúng tập cần dọn (query đó hardcode isArchived=false cho B4).
    List<Task> findByWorkspaceId(String workspaceId);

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
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.assigneeId = :assigneeId, t.status = :status, " +
            "t.claimSource = :claimSource, t.claimedAt = :claimedAt, t.assignedById = :assignedById, " +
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
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.assigneeId = null, t.status = :status, t.deadline = null, " +
            "t.claimSource = :claimSource, t.claimedAt = null, t.assignedById = null, " +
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
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.assigneeId = :assigneeId, t.status = :status, " +
            "t.claimSource = :claimSource, t.claimedAt = :claimedAt, t.assignedById = null, " +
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
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.assigneeId = null, t.status = :status, t.deadline = null, " +
            "t.claimSource = :claimSource, t.claimedAt = null, t.assignedById = null, " +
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

    // Sửa thông tin task (UpdateTaskRequest) — KHÔNG đụng status/assignee, 2 việc đó có CAS riêng ở
    // trên với guard riêng (D1/C1/C2).
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.title = :title, t.deadline = :deadline, t.type = :type, " +
            "t.value = :value, t.jobPriceUSD = :jobPriceUSD, t.wageVND = :wageVND, " +
            "t.exchangeRate = :exchangeRate, t.profitVND = :profitVND, t.references = :references, " +
            "t.resources = :resources, " +
            "t.notesVi = :notesVi, t.notesEn = :notesEn, t.fileLink = :fileLink, " +
            "t.collectFilesLink = :collectFilesLink, " +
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

    // F07 C2 bridge (#30): ghi clientReview/productLink SAU KHI flip A5 đã commit ở transaction khác
    // (xem TaskSyncServiceImpl.onTaskSentToClient) — CAS riêng, KHÔNG gộp vào casUpdateStatus, vì 2
    // câu này chạy ở 2 transaction khác nhau với version đọc lại mỗi lần. 0 dòng ⇒ task đã đổi dưới
    // chân bridge (vd version conflict) — bridge chỉ log, KHÔNG throw (#32, best-effort).
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.clientReview = :clientReview, t.productLink = :productLink, " +
            "t.version = t.version + 1 WHERE t.id = :id AND t.version = :expectedVersion")
    int casUpdateClientReview(@Param("id") String id,
                               @Param("clientReview") String clientReview,
                               @Param("productLink") String productLink,
                               @Param("expectedVersion") int expectedVersion);

    // F08 C6/C7 (msg#51/#54): khách quyết định trên /r/ ⇒ đóng dấu clientReview. KHÔNG dùng
    // casUpdateClientReview ở trên: câu đó CAS theo version và ghi kèm productLink, hợp cho bridge
    // của F07 (nó vừa mint xong share link nên có productLink mới để ghi) nhưng sai cho F08 — khách
    // không có productLink nào để ghi, và ghi null vào đó sẽ XOÁ link sản phẩm của task.
    //
    // Điều kiện guard nằm TRONG WHERE, đúng ngữ nghĩa `task.updateMany` của diagram (msg#54 ghi rõ
    // "guarded on isArchived + old status"): task đã lưu trữ hoặc đã kết thúc vòng đời (Hoàn tất/Đã
    // huỷ — cả hai chính tả, xem TaskStatusCatalog.TERMINAL) thì một quyết định của khách KHÔNG được
    // đụng vào nữa. Đây là "luật terminal" của F07 §4 áp cho đúng đường của F08.
    //
    // `clientReview IS DISTINCT FROM :clientReview` là bất biến (idempotency) mà listener backup C10
    // dựa vào: chạy lần hai với cùng giá trị ⇒ 0 dòng, không bơm thêm một nhịp version nào và không
    // đá vào CAS của bất kỳ ai khác. 0 dòng ở đây KHÔNG phải lỗi — caller chỉ log, không throw.
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Task t SET t.clientReview = :clientReview, t.version = t.version + 1 " +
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

    /**
     * Payout currencies (V65) — the same pay as {@link #sumValueByAssigneeIdForStatuses}, split by the currency each
     * task's pay was agreed in, so payroll can show a member paid in that currency the amounts as agreed instead of
     * converting them through dong and back. {@code totalAmount} sums {@code editorAmount}; {@code valueWithoutAmount}
     * is the dong value of any task that has no agreed amount, which the caller has to convert itself.
     */
    @Query("SELECT t.assigneeId AS assigneeId, t.editorCurrency AS editorCurrency, " +
            "COALESCE(SUM(t.value), 0) AS totalValue, COALESCE(SUM(t.editorAmount), 0) AS totalAmount, " +
            "COALESCE(SUM(CASE WHEN t.editorAmount IS NULL THEN t.value ELSE 0 END), 0) AS valueWithoutAmount " +
            "FROM Task t WHERE t.workspaceId = :workspaceId AND t.assigneeId IS NOT NULL " +
            "AND t.status IN :statuses GROUP BY t.assigneeId, t.editorCurrency")
    List<AssigneePayByCurrencyProjection> sumPayByAssigneeIdAndCurrencyForStatuses(
            @Param("workspaceId") String workspaceId, @Param("statuses") Collection<String> statuses);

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
            + "AND t.invoiceStatus = :#{T(xyz.hustlytasker.task.entity.InvoiceTaskStatus).UNBILLED}")
    List<Task> findUnbilledTasksByWorkspaceIdAndClientIdIn(@Param("workspaceId") String workspaceId,
                                                            @Param("clientIds") Collection<Integer> clientIds);

    /**
     * F14 msg#19 — pre-check TRƯỚC khi mở transaction claim: đếm trong tập {@code taskIds} admin đã chọn
     * bao nhiêu dòng ĐÃ {@code INVOICED} rồi. {@code billedCount > 0} ném lỗi "already invoiced" trước cả
     * khi chạm transaction — cùng hình dạng msg#14 fast-path của F13 ({@code PayrollLockRepository}),
     * khác với race guard thật (msg#23-25 ngay dưới) chạy TRONG transaction.
     */
    long countByIdInAndInvoiceStatus(Collection<String> ids, InvoiceTaskStatus status);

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
            + "AND t.invoiceStatus = :#{T(xyz.hustlytasker.task.entity.InvoiceTaskStatus).UNBILLED}")
    int claimUnbilledTasksForInvoice(@Param("taskIds") Collection<String> taskIds,
                                      @Param("workspaceId") String workspaceId,
                                      @Param("invoiceId") String invoiceId);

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

    /**
     * P4 {@code E1} — tiêu đề + khoá khách hàng/dự án của một nhúm task, cho màn "Hồ sơ vi phạm"
     * ({@code getStaffErrorLogsDetail} nhóm các dòng lỗi theo task rồi hiện tên task, tên khách và
     * tên dự án).
     *
     * <p>Trả PROJECTION chứ không {@link Task}: caller ({@code analytics}) chỉ cần bốn cột và không
     * được phép cầm cả entity của module khác. {@code clientId}/{@code projectId} là KHOÁ THÔ — tên
     * hiển thị do caller tự resolve qua {@code client::repository}/{@code crm::repository}, vì cả
     * hai bảng đó thuộc module khác và {@code task} không đọc được {@code Project} (khai cạnh
     * {@code task -> crm} sẽ đóng vòng: {@code crm} đã phụ thuộc {@code task::repository}).
     */
    List<TaskRefProjection> findByWorkspaceIdAndIdIn(String workspaceId, Collection<String> ids);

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

    interface TaskRefProjection {
        String getId();

        String getTitle();

        Integer getClientId();

        Integer getProjectId();
    }

    interface AssigneeRevenueProjection {
        String getAssigneeId();

        BigDecimal getTotalValue();

        Long getTaskCount();
    }

    interface AssigneePayByCurrencyProjection {
        String getAssigneeId();

        String getEditorCurrency();

        BigDecimal getTotalValue();

        BigDecimal getTotalAmount();

        BigDecimal getValueWithoutAmount();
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
}
