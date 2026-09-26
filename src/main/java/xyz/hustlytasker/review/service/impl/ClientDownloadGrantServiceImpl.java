package xyz.hustlytasker.review.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.review.dto.response.ClientDownloadGrantResponse;
import xyz.hustlytasker.review.service.ClientDownloadGrantService;
import xyz.hustlytasker.review.util.ClientDownloadRule;
import xyz.hustlytasker.review.util.ReviewSendPolicy;
import xyz.hustlytasker.task.entity.Task;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskAccessGuard;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.Clock;
import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class ClientDownloadGrantServiceImpl implements ClientDownloadGrantService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    private final TaskRepository taskRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ReviewSendPolicy reviewSendPolicy;
    private final ClientDownloadRule clientDownloadRule;
    private final Clock clock;

    @Override
    @Transactional
    public ClientDownloadGrantResponse setGranted(String callerUserId, String taskId, boolean granted) {
        Task task = taskRepository.findById(taskId).orElseThrow(() -> new AppException(ErrorCode.TASK_NOT_FOUND));
        workspaceAccessService.verifyAccess(callerUserId, task.getWorkspaceId(), WorkspaceRole.MEMBER);
        boolean admin = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerUserId, task.getWorkspaceId())
                .map(WorkspaceMember::getRole).map(TaskAccessGuard::isAdmin).orElse(false);
        if (!reviewSendPolicy.maySendToClient(callerUserId, admin, task)) {
            throw new AppException(ErrorCode.REVIEW_CLIENT_LINK_NOT_ALLOWED);
        }

        task.setClientDownloadGranted(granted);
        task.setClientDownloadGrantedAt(granted ? LocalDateTime.now(clock) : null);
        task.setClientDownloadGrantedById(granted ? callerUserId : null);
        Task saved = taskRepository.saveAndFlush(task);

        AUDIT_LOG.info("event=CLIENT_DOWNLOAD_GRANT userId={} workspaceId={} taskId={} granted={}",
                callerUserId, task.getWorkspaceId(), taskId, granted);
        return new ClientDownloadGrantResponse(saved.getId(), saved.isClientDownloadGranted(),
                saved.getClientDownloadGrantedAt(), saved.getClientDownloadGrantedById(),
                clientDownloadRule.policyFor(task.getWorkspaceId()).name());
    }
}
