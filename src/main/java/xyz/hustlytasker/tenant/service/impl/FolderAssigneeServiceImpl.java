package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.dto.response.AssignableOutsiderResponse;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.FolderAssigneeService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.tenant.util.ProfileMemberGuard;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.entity.UserRole;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class FolderAssigneeServiceImpl implements FolderAssigneeService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");

    /** Staff of an agency. A CLIENT has a ProfileAccess row too, and never joins a folder. */
    private static final List<ProfileRole> STAFF_ROLES = List.of(ProfileRole.OWNER, ProfileRole.ADMIN, ProfileRole.USER);

    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceRepository workspaceRepository;
    private final ProfileAccessRepository profileAccessRepository;
    private final UserRepository userRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final AuditPort tenantAuditPort;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public boolean canJoin(String userId, String profileId) {
        return profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .map(ProfileAccess::getRole)
                .filter(STAFF_ROLES::contains)
                .isPresent()
                && userRepository.findById(userId).filter(FolderAssigneeServiceImpl::isActive).isPresent();
    }

    @Override
    @Transactional
    public void addIfOutsider(String callerId, String userId, Workspace workspace) {
        if (workspaceMemberRepository.existsByUserIdAndWorkspaceId(userId, workspace.getId())) {
            return;
        }
        String profileId = workspace.getProfileId();
        // Held to commit, and removal from the agency holds it too: past this line they are in the agency until the row is in.
        profileAccessRepository.acquireMemberLock(ProfileMemberGuard.memberLockKey(profileId, userId));
        if (!canJoin(userId, profileId)) {
            throw new AppException(ErrorCode.TASK_ASSIGNEE_NOT_IN_WORKSPACE);
        }
        if (workspaceMemberRepository.insertAssignedOnly(userId, workspace.getId(), LocalDateTime.now(clock)) == 0) {
            return;
        }
        AUDIT_LOG.info("event=MEMBER_JOINED userId={} workspaceId={} invitedById={} role={} byAssignment=true",
                userId, workspace.getId(), callerId, WorkspaceRole.MEMBER);
        auditAfterCommit(workspace, callerId, userId);
    }

    /** After the commit: the audit row is written in its own transaction, and a version conflict later on undoes the join. */
    private void auditAfterCommit(Workspace workspace, String callerId, String userId) {
        Runnable audit = () -> {
            try {
                tenantAuditPort.record(workspace.getId(), workspace.getProfileId(), callerId,
                        "member.added_by_assignment", "WorkspaceMember", userId);
            } catch (RuntimeException e) {
                log.warn("membership.audit_write_failed action=member.added_by_assignment workspaceId={} userId={}",
                        workspace.getId(), userId, e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    audit.run();
                }
            });
        } else {
            audit.run();
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<AssignableOutsiderResponse> outsiders(String callerId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }

        Set<String> inFolder = workspaceMemberRepository.findByWorkspaceId(workspaceId).stream()
                .map(WorkspaceMember::getUserId)
                .collect(Collectors.toSet());
        List<String> outside = profileAccessRepository.findByProfileIdAndRoleIn(workspace.getProfileId(), STAFF_ROLES).stream()
                .map(ProfileAccess::getUserId)
                .filter(id -> !inFolder.contains(id))
                .toList();
        if (outside.isEmpty()) {
            return List.of();
        }
        return userRepository.findAllById(outside).stream()
                .filter(FolderAssigneeServiceImpl::isActive)
                .map(AssignableOutsiderResponse::of)
                .sorted(Comparator.comparing(FolderAssigneeServiceImpl::sortName, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    private static String sortName(AssignableOutsiderResponse person) {
        String name = person.getDisplayName() != null && !person.getDisplayName().isBlank()
                ? person.getDisplayName() : person.getUsername();
        return name == null ? "" : name;
    }

    /** Not locked for good: the rule {@code TaskManagerResolver.isActive} applies to task notices and Managers. */
    private static boolean isActive(User user) {
        return user.getRole() != UserRole.LOCKED && user.getRole() != UserRole.CLIENT;
    }
}
