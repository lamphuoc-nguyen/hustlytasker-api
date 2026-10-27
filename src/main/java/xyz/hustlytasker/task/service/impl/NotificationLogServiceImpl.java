package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.task.dto.response.NotificationLogResponse;
import xyz.hustlytasker.task.repository.NotificationLogRepository;
import xyz.hustlytasker.task.scope.MoneyVisibility;
import xyz.hustlytasker.task.scope.ViewScopeResolver;
import xyz.hustlytasker.task.service.NotificationLogService;
import xyz.hustlytasker.tenant.entity.WorkspaceInvitation;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceInvitationRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** See {@link NotificationLogService}. */
@Service
@RequiredArgsConstructor
public class NotificationLogServiceImpl implements NotificationLogService {

    static final int MAX_LIMIT = 200;

    /**
     * BE-SAL (D2): the wage sentence of the editor's "Task completed" notice ({@code TaskStatusNotices.completed}:
     * {@code " Your wage for this task: 1.500.000 đ."}, one space between the amount and its currency). It is the editor's own
     * pay: the log shows it only to a reader whose VIEW_MONEY covers the task, or to the person it was sent to.
     */
    static final Pattern WAGE_SENTENCE = Pattern.compile("\\s*Your wage for this task: \\S+ [^\\s.]+\\.");

    private final WorkspaceAccessService workspaceAccessService;
    private final NotificationLogRepository logRepository;
    private final WorkspaceInvitationRepository invitationRepository;
    /** QA S6 (BUG-S6-006): names the people an entry went to, members or not. */
    private final UserRepository userRepository;
    private final Clock clock;
    /** BE-SAL: the caller's VIEW_MONEY, read per request (P08) — what decides whether another person's wage is shown. */
    private final ViewScopeResolver viewScopeResolver;

    @Override
    @Transactional(readOnly = true)
    public NotificationLogResponse log(String callerUserId, String workspaceId, LocalDateTime before, int limit) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        int size = Math.max(1, Math.min(limit, MAX_LIMIT));
        LocalDateTime cursor = before == null ? LocalDateTime.now(clock).plusMinutes(1) : before;
        MoneyVisibility money = viewScopeResolver == null ? MoneyVisibility.none(callerUserId)
                : viewScopeResolver.money(callerUserId, workspaceId);

        List<Object[]> rows = logRepository.findPage(workspaceId, cursor, PageRequest.of(0, size + 1));
        boolean more = rows.size() > size;
        List<Object[]> page = more ? rows.subList(0, size) : rows;

        // QA S6 (BUG-S6-006): every recipient on this page, named from the account itself. Members and non-members
        // alike — an invitation's recipient is never a member yet, which is exactly the case the page got wrong.
        Set<String> recipientIds = new LinkedHashSet<>();
        for (Object[] row : page) {
            recipientIds.add(((Notification) row[0]).getUserId());
        }
        List<WorkspaceInvitation> invites = invitationRepository.findByWorkspaceIdOrderByCreatedAtDesc(workspaceId);
        invites.forEach(invite -> recipientIds.add(invite.getInvitedUserId()));
        Map<String, String> nameById = namesById(recipientIds);

        List<NotificationLogResponse.Entry> entries = new ArrayList<>();
        for (Object[] row : page) {
            Notification n = (Notification) row[0];
            Integer taskClientId = row.length > 2 ? (Integer) row[2] : null;
            entries.add(new NotificationLogResponse.Entry(
                    n.getId(), "NOTIFICATION", n.getType().name(), n.getTitle(),
                    visibleBody(n.getBody(), money, taskClientId, n.getUserId()),
                    n.getUserId(), null, nameById.get(n.getUserId()), n.getTaskId(), (String) row[1], n.getCreatedAt(),
                    n.isRead() ? "READ" : "UNREAD",
                    n.getEmailSentAt() != null ? "SENT" : "NOT_SENT", n.getEmailSentAt(),
                    n.getPushSentAt() != null ? "SENT" : null));
        }
        LocalDateTime oldest = entries.isEmpty() ? null : entries.getLast().createdAt();

        // Invitations go out by email only; they join the page they fall in (all of them when there's no older page).
        for (WorkspaceInvitation invite : invites) {
            LocalDateTime at = invite.getCreatedAt();
            if (at == null || !at.isBefore(cursor) || (more && oldest != null && at.isBefore(oldest))) {
                continue;
            }
            entries.add(new NotificationLogResponse.Entry(
                    invite.getId(), "INVITATION", invite.isClientInvite() ? "CLIENT_INVITATION" : "WORKSPACE_INVITATION",
                    invite.isClientInvite() ? "Invited to the client portal" : "Invited to join the workspace",
                    "As " + invite.getRole().name().toLowerCase() + (invite.getMessage() == null || invite.getMessage().isBlank()
                            ? "" : " — “" + invite.getMessage().strip() + "”"),
                    invite.getInvitedUserId(), invite.getInvitedEmail(), nameById.get(invite.getInvitedUserId()),
                    null, null, at,
                    null, invite.getStatus().name(), null, null));
        }
        entries.sort(Comparator.comparing(NotificationLogResponse.Entry::createdAt).reversed());
        return new NotificationLogResponse(entries, more ? oldest : null);
    }

    /** The display name of each id that still resolves to an account: the person's own name, else their username. */
    private Map<String, String> namesById(Set<String> userIds) {
        List<String> ids = userIds.stream().filter(Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<String, String> names = new HashMap<>();
        for (User user : userRepository.findAllById(ids)) {
            String name = user.getDisplayName() != null && !user.getDisplayName().isBlank()
                    ? user.getDisplayName() : user.getUsername();
            if (name != null) {
                names.put(user.getId(), name);
            }
        }
        return names;
    }

    /**
     * BE-SAL (D2): a notice's body as this reader may see it — the wage sentence is dropped unless the wage rule of the task
     * itself allows it ({@link MoneyVisibility#wage}: VIEW_MONEY covers the task's project, or the reader is the person the
     * notice went to). Everything else in the body is kept.
     */
    static String visibleBody(String body, MoneyVisibility money, Integer taskClientId, String recipientUserId) {
        if (body == null || (money != null && money.wage(taskClientId, recipientUserId))) {
            return body;
        }
        return WAGE_SENTENCE.matcher(body).replaceAll("");
    }
}
