package xyz.hustlytasker.portal.service.impl;

import xyz.hustlytasker.billing.service.EntitlementsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.portal.dto.response.ClientRequestAcceptResponse;
import xyz.hustlytasker.portal.dto.response.ClientRequestDetailResponse;
import xyz.hustlytasker.portal.dto.response.ClientRequestSummaryResponse;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;
import xyz.hustlytasker.portal.repository.ClientTaskRequestRepository;
import xyz.hustlytasker.portal.service.ClientRequestActionsService;
import xyz.hustlytasker.portal.util.ClientRequestTaskContent;
import xyz.hustlytasker.portal.util.PortalTextSanitizer;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.task.dto.request.CreateTaskRequest;
import xyz.hustlytasker.task.dto.response.TaskResponse;
import xyz.hustlytasker.task.service.TaskService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.LocalDateTime;
import java.util.List;

/**
 * F10 cụm 2 (msg#22-52). Xem javadoc {@link ClientRequestActionsService} và
 * `F10_CLIENT_REQUEST_INBOX_CHECKLIST.md` §1 cho các quyết định A1-A6.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientRequestActionsServiceImpl implements ClientRequestActionsService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    // msg#27 — inbox chỉ hiện những gì CHƯA xử lý; ACCEPTED/REJECTED "ẩn khỏi inbox" (msg#41/#52).
    private static final List<ClientRequestStatus> UNRESOLVED = List.of(
            ClientRequestStatus.NEW, ClientRequestStatus.REVIEWING);

    private final ClientTaskRequestRepository requestRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final TaskService taskService;
    private final RateLimitService rateLimitService;
    private final EntitlementsService entitlementsService;

    @Override
    public Page<ClientRequestSummaryResponse> list(String callerUserId, String workspaceId,
                                                   ClientRequestStatus status, Pageable pageable) {
        // msg#24 (nhánh 403: msg#25-26) — verifyProfileAdminAccess đọc nghĩa đen là "ADMIN của Workspace này", cùng lời
        // gọi F04 createTask/F05 B2 toggleMarketplace đã dùng — không phải nguyên tắc truy cập mới.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);

        List<ClientRequestStatus> statuses = status == null ? UNRESOLVED : List.of(status);
        return requestRepository.findByWorkspaceIdAndStatusIn(workspaceId, statuses, pageable)
                .map(ClientRequestSummaryResponse::fromEntity);
    }

    @Override
    public ClientRequestDetailResponse get(String callerUserId, String workspaceId, String requestId) {
        // Cùng guard ADMIN với list(); đường đọc nên không đòi workspace ACTIVE (list() cũng không đòi).
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        // id + workspaceId + profileId như loadForAction — không bao giờ findById một mình.
        return ClientRequestDetailResponse.fromEntity(loadForAction(workspaceId, workspace.getProfileId(), requestId));
    }

    @Override
    public long unreadCount(String callerUserId, String workspaceId) {
        // A3 — cùng guard với list(), không đọc lộ số lượng cho người ngoài workspace.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        return requestRepository.countByWorkspaceIdAndStatusIn(workspaceId, UNRESOLVED);
    }

    @Override
    @Transactional
    public ClientRequestAcceptResponse accept(String callerUserId, String workspaceId, String requestId) {
        if (!rateLimitService.isClientRequestActionAllowed(callerUserId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        Workspace workspace = loadActiveWorkspaceForAdmin(callerUserId, workspaceId);
        // F17 E: duyệt yêu cầu tạo Task (ghi) + CLIENT_INTAKE là tính năng Agency+.
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        entitlementsService.requireFeature(workspace.getProfileId(), "CLIENT_INTAKE");
        ClientTaskRequest request = loadForActionForUpdate(workspaceId, workspace.getProfileId(), requestId);

        // msg#34 — guard chỉ chặn "đã ACCEPTED", KHÔNG chặn "đã REJECTED": một yêu cầu bị từ chối vẫn
        // duyệt được sau đó (checklist §1/§4 — hành vi thật của diagram, không phải lỗ hổng cần vá).
        if (request.getStatus() == ClientRequestStatus.ACCEPTED) {
            throw new AppException(ErrorCode.PORTAL_CLIENT_REQUEST_ALREADY_ACCEPTED);
        }

        // msg#35 — A1: qua TaskService.createTask thật, không tự taskRepository.save(...), để
        // claimSource/version/TaskStatusCatalog.statusForAssignee(null)/dòng audit TASK_CREATE đều đến
        // từ đúng một chỗ đã sở hữu chúng.
        // Owner decision 2026-10-27 (rich-text audit #6): the request's own content goes into the task, not just its
        // title — its notes, script, video list and type become a "From the client's request" block in the task's
        // notes, and each link field that holds one web address also fills the matching task link. The portal stored
        // the text HTML-escaped (PortalTextSanitizer), so the title is unescaped and the notes block keeps the escaping.
        TaskResponse task = taskService.createTask(callerUserId, workspaceId, CreateTaskRequest.builder()
                .title(HtmlUtils.htmlUnescape(request.getTitle()))
                .clientId(request.getClientId())
                // V108: the wish's three deadline fields — the moment, all-day or not, and the zone the client picked it in.
                .deadline(request.getDesiredDeadline() == null ? null
                        : request.getDesiredDeadline().toInstant(java.time.ZoneOffset.UTC).toString())
                .deadlineAllDay(request.getDesiredDeadline() == null ? null
                        : Boolean.TRUE.equals(request.getDesiredDeadlineAllDay()))
                .deadlineTimeZone(request.getDesiredDeadline() == null ? null
                        : request.getDesiredDeadlineTimeZone() != null ? request.getDesiredDeadlineTimeZone()
                        : "Asia/Ho_Chi_Minh")
                .notesEn(ClientRequestTaskContent.notesHtml(request))
                .links(ClientRequestTaskContent.links(request))
                .collectFilesLink(ClientRequestTaskContent.singleUrl(request.getCollectFile()))
                .build());

        // msg#38 — reviewedById/reviewedAt cùng lượt với taskId (A6's sibling: cả hai nhánh terminal đều
        // ghi ai/khi nào xử lý, không chỉ nhánh accept).
        request.setStatus(ClientRequestStatus.ACCEPTED);
        request.setTaskId(task.getId());
        request.setReviewedById(callerUserId);
        request.setReviewedAt(LocalDateTime.now());
        requestRepository.save(request);

        AUDIT_LOG.info("event=PORTAL_CLIENT_REQUEST_ACCEPTED requestId={} taskId={} workspaceId={} userId={}",
                request.getId(), task.getId(), workspaceId, callerUserId);

        // A5 — sequence không vẽ bước thông báo lại cho khách; Client chưa có email/đăng nhập (cùng
        // ranh giới notifyGuestsOfAsset của F07). TODO(F15?): gửi thông báo accept/reject cho khách khi
        // kênh đó tồn tại.

        return ClientRequestAcceptResponse.builder()
                .requestId(request.getId())
                .taskId(task.getId())
                .success(true)
                .build();
    }

    @Override
    @Transactional
    public void reject(String callerUserId, String workspaceId, String requestId, String note) {
        if (!rateLimitService.isClientRequestActionAllowed(callerUserId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        Workspace workspace = loadActiveWorkspaceForAdmin(callerUserId, workspaceId);
        // AF A2.3 (OPEN_ITEMS N44 (3)): từ chối yêu cầu là quyết định GHI lên request (status/note/reviewedBy) — accept đã
        // gate từ F17 E, reject thì chưa. Không gate CLIENT_INTAKE ở đây: từ chối không tiêu tính năng nào.
        entitlementsService.assertWriteAllowed(workspace.getProfileId());
        ClientTaskRequest request = loadForActionForUpdate(workspaceId, workspace.getProfileId(), requestId);

        // msg#47 — cùng guard "đã ACCEPTED" như accept(), không phải "đã REJECTED" (§1/§4).
        if (request.getStatus() == ClientRequestStatus.ACCEPTED) {
            throw new AppException(ErrorCode.PORTAL_CLIENT_REQUEST_ALREADY_ACCEPTED);
        }

        // msg#48 — sanitizeClientText, cùng hàm F09 D1 dùng cho title.
        request.setStatus(ClientRequestStatus.REJECTED);
        request.setRejectionNote(PortalTextSanitizer.sanitizeClientText(note));
        // A6 — set cùng lượt với accept(), dù msg#49 chỉ nêu rejectionNote.
        request.setReviewedById(callerUserId);
        request.setReviewedAt(LocalDateTime.now());
        requestRepository.save(request);

        AUDIT_LOG.info("event=PORTAL_CLIENT_REQUEST_REJECTED requestId={} workspaceId={} userId={}",
                request.getId(), workspaceId, callerUserId);
    }

    private Workspace loadActiveWorkspaceForAdmin(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        // F04-8/F05 B2/F08 F6's lesson lặp lại lần thứ tư: verifyAccess đọc WorkspaceMember, không bao
        // giờ tự load Workspace — thiếu dòng này thì một workspace đã trashed vẫn nhận task mới.
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        return workspace;
    }

    // msg#32/#45 — id + workspaceId + profileId, không bao giờ findById một mình (IDOR chuẩn của dự án).
    private ClientTaskRequest loadForAction(String workspaceId, String profileId, String requestId) {
        return requestRepository.findByIdAndWorkspaceIdAndProfileId(requestId, workspaceId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PORTAL_CLIENT_REQUEST_NOT_FOUND));
    }

    // N79 (đợt rà SQL 2026-10-29) — bản khoá dòng cho accept/reject. Lượt đến sau chờ khoá, rồi đọc trạng thái đã commit
    // của lượt trước: đã ACCEPTED thì ném 1187 ở guard ngay sau đó, không tạo Task thứ hai. Khoá giữ suốt createTask (cùng
    // transaction), chỉ một dòng request. Rate limit vẫn kiểm trước khoá. get() vẫn dùng loadForAction, không khoá.
    private ClientTaskRequest loadForActionForUpdate(String workspaceId, String profileId, String requestId) {
        return requestRepository.findByIdAndWorkspaceIdAndProfileIdForUpdate(requestId, workspaceId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PORTAL_CLIENT_REQUEST_NOT_FOUND));
    }
}
