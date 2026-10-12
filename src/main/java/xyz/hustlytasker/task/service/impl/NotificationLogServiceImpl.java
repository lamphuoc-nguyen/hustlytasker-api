package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.task.dto.response.NotificationLogResponse;
import xyz.hustlytasker.task.repository.NotificationLogRepository;
import xyz.hustlytasker.task.service.NotificationLogService;
import xyz.hustlytasker.tenant.entity.WorkspaceInvitation;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** See {@link NotificationLogService}. */
@Service
@RequiredArgsConstructor
public class NotificationLogServiceImpl implements NotificationLogService {

    static final int MAX_LIMIT = 200;

    private final WorkspaceAccessService workspaceAccessService;
    private final NotificationLogRepository logRepository;
    private final WorkspaceInvitationRepository invitationRepository;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public NotificationLogResponse log(String callerUserId, String workspaceId, LocalDateTime before, int limit) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        int size = Math.max(1, Math.min(limit, MAX_LIMIT));
        LocalDateTime cursor = before == null ? LocalDateTime.now(clock).plusMinutes(1) : before;

        List<Object[]> rows = logRepository.findPage(workspaceId, cursor, PageRequest.of(0, size + 1));
        boolean more = rows.size() > size;
        List<NotificationLogResponse.Entry> entries = new ArrayList<>();
        for (Object[] row : more ? rows.subList(0, size) : rows) {
            Notification n = (Notification) row[0];
            entries.add(new NotificationLogResponse.Entry(
                    n.getId(), "NOTIFICATION", n.getType().name(), n.getTitle(), n.getBody(),
                    n.getUserId(), null, n.getTaskId(), (String) row[1], n.getCreatedAt(),
                    n.isRead() ? "READ" : "UNREAD",
                    n.getEmailSentAt() != null ? "SENT" : "NOT_SENT", n.getEmailSentAt(),
                    n.getPushSentAt() != null ? "SENT" : null));
        }
        LocalDateTime oldest = entries.isEmpty() ? null : entries.getLast().createdAt();

        // Invitations go out by email only; they join the page they fall in (all of them when there's no older page).
        for (WorkspaceInvitation invite : invitationRepository.findByWorkspaceIdOrderByCreatedAtDesc(workspaceId)) {
            LocalDateTime at = invite.getCreatedAt();
            if (at == null || !at.isBefore(cursor) || (more && oldest != null && at.isBefore(oldest))) {
                continue;
            }
            entries.add(new NotificationLogResponse.Entry(
                    invite.getId(), "INVITATION", invite.isClientInvite() ? "CLIENT_INVITATION" : "WORKSPACE_INVITATION",
                    invite.isClientInvite() ? "Invited to the client portal" : "Invited to join the workspace",
                    "As " + invite.getRole().name().toLowerCase() + (invite.getMessage() == null || invite.getMessage().isBlank()
                            ? "" : " — “" + invite.getMessage().strip() + "”"),
                    invite.getInvitedUserId(), invite.getInvitedEmail(), null, null, at,
                    null, invite.getStatus().name(), null, null));
        }
        entries.sort(Comparator.comparing(NotificationLogResponse.Entry::createdAt).reversed());
        return new NotificationLogResponse(entries, more ? oldest : null);
    }
}
