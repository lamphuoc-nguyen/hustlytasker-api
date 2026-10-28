package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import xyz.hustlytasker.task.util.TaskDeadlines;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.entity.NotificationType;
import xyz.hustlytasker.portal.dto.request.SubmitClientRequestRequest;
import xyz.hustlytasker.portal.dto.response.PortalClientRequestResponse;
import xyz.hustlytasker.portal.dto.response.PortalRequestSummaryResponse;
import xyz.hustlytasker.portal.entity.ClientRequestStatus;
import xyz.hustlytasker.portal.entity.ClientTaskRequest;
import xyz.hustlytasker.portal.repository.ClientTaskRequestRepository;
import xyz.hustlytasker.portal.service.ClientTaskRequestService;
import xyz.hustlytasker.portal.service.ShareLinkScope;
import xyz.hustlytasker.portal.util.PortalTextSanitizer;
import xyz.hustlytasker.portal.util.ProfileAdminNotifier;

import java.util.List;

/**
 * F09 D1. Xem javadoc {@link ClientTaskRequestService}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientTaskRequestServiceImpl implements ClientTaskRequestService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final ClientTaskRequestRepository requestRepository;
    private final ProfileAdminNotifier profileAdminNotifier;
    private final ClientRepository clientRepository;

    /** CRM "Receive requests" switch ({@code Client.acceptsRequests}); a missing row counts as off. */
    private boolean acceptsRequests(Integer clientId) {
        return clientRepository.findById(clientId)
                .map(c -> Boolean.TRUE.equals(c.getAcceptsRequests()))
                .orElse(false);
    }

    @Override
    @Transactional
    public PortalClientRequestResponse submit(ShareLinkScope scope, SubmitClientRequestRequest request) {
        // msg#39 "Invalid period / Invalid brand" — MỘT thông báo cho cả hai kiểm scope, §3 cụm 4 decode:
        // period = Workspace, brand = Client/sub-client.
        if (!scope.coversWorkspace(request.getWorkspaceId())) {
            throw new AppException(ErrorCode.PORTAL_REQUEST_SCOPE_INVALID);
        }
        Integer clientId = request.getClientId() != null ? request.getClientId() : scope.rootClientId();
        if (!scope.coversClient(clientId)) {
            throw new AppException(ErrorCode.PORTAL_REQUEST_SCOPE_INVALID);
        }
        // Checked after the scope guard so an out-of-scope id can't probe another client's switch. The
        // link's root client being off blocks every brand under it, not just the root itself.
        if (!acceptsRequests(scope.rootClientId()) || !acceptsRequests(clientId)) {
            throw new AppException(ErrorCode.PORTAL_REQUESTS_DISABLED);
        }

        String title = PortalTextSanitizer.sanitizeClientText(request.getTitle());
        if (title == null) {
            throw new AppException(ErrorCode.PORTAL_REQUEST_SCOPE_INVALID);
        }

        // V103: the wished deadline is read like a task's (400 on a malformed value or zone), before anything is written.
        TaskDeadlines.Value desired = TaskDeadlines.parse(request.getDesiredDeadline(), request.getDesiredDeadlineDate(),
                request.getDesiredDeadlineAllDay(), request.getDesiredDeadlineTimeZone(), TaskDeadlines.ZONE);

        ClientTaskRequest saved;
        try {
            saved = requestRepository.saveAndFlush(ClientTaskRequest.builder()
                    .profileId(scope.profileId())
                    .workspaceId(request.getWorkspaceId())
                    .clientId(clientId)
                    .viaShareLinkId(scope.shareLinkId())
                    .submittedVia("SHARE_LINK")
                    .title(title)
                    .videoList(PortalTextSanitizer.sanitizeClientText(request.getVideoList()))
                    .desiredType(PortalTextSanitizer.sanitizeClientText(request.getDesiredType()))
                    .desiredDeadline(desired == null ? null : desired.utc())
                    .desiredDeadlineAllDay(desired != null && desired.allDay())
                    .desiredDeadlineTimeZone(desired == null ? null : desired.timeZone())
                    .rawFootage(PortalTextSanitizer.sanitizeClientText(request.getRawFootage()))
                    .collectFile(PortalTextSanitizer.sanitizeClientText(request.getCollectFile()))
                    .bRoll(PortalTextSanitizer.sanitizeClientText(request.getBRoll()))
                    .refs(PortalTextSanitizer.sanitizeClientText(request.getRefs()))
                    .submitFolder(PortalTextSanitizer.sanitizeClientText(request.getSubmitFolder()))
                    .script(PortalTextSanitizer.sanitizeClientText(request.getScript()))
                    .notes(PortalTextSanitizer.sanitizeClientText(request.getNotes()))
                    .status(ClientRequestStatus.NEW)
                    .build());
        } catch (Exception e) {
            // msg#41 — nhánh alt riêng của diagram cho lỗi ghi DB, không phải 500 chung chung.
            log.error("F09 D1: không tạo được ClientTaskRequest cho profileId={} shareLinkId={}",
                    scope.profileId(), scope.shareLinkId(), e);
            throw new AppException(ErrorCode.PORTAL_REQUEST_SUBMIT_FAILED);
        }

        // msg#42 — TASK_CLIENT_SUBMITTED đã có sẵn trong cả enum Java lẫn Postgres (A8), F09 là NGƯỜI
        // GHI ĐẦU TIÊN. AFTER_COMMIT qua ProfileAdminNotifier, không ghi thẳng trong transaction này —
        // cùng bài học F05 (review 2026-08-21): một lỗi thông báo không được cuốn theo request đã lưu.
        profileAdminNotifier.notifyAdmins(scope.profileId(), NotificationType.TASK_CLIENT_SUBMITTED,
                "New task request from a client",
                "A client sent a new request: \"" + title + "\".");

        AUDIT_LOG.info("event=PORTAL_CLIENT_REQUEST_SUBMITTED requestId={} profileId={} shareLinkId={}",
                saved.getId(), scope.profileId(), scope.shareLinkId());

        return PortalClientRequestResponse.builder().requestId(saved.getId()).success(true).build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PortalRequestSummaryResponse> listRequests(ShareLinkScope scope) {
        // Phạm vi rỗng thì không gọi DB — cùng lý do PortalSnapshotServiceImpl.build: `IN ()` không hợp lệ ở một số provider.
        if (scope.workspaceIds().isEmpty() || scope.clientIds().isEmpty()) {
            return List.of();
        }
        // Lọc theo PHẠM VI của link, không theo viaShareLinkId: khách được phát link mới (link cũ bị thu hồi) vẫn phải thấy
        // những gì mình đã gửi trước đó. Workspace ngoài danh sách ACTIVE rơi ra tự nhiên, cùng luật với snapshot.
        return requestRepository
                .findTop100ByProfileIdAndWorkspaceIdInAndClientIdInOrderByCreatedAtDesc(
                        scope.profileId(), scope.workspaceIds(), scope.clientIds())
                .stream()
                .map(PortalRequestSummaryResponse::fromEntity)
                .toList();
    }
}
