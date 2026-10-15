package xyz.hustlytasker.tenant.access.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.tenant.access.AccessPermission;
import xyz.hustlytasker.tenant.access.EffectiveAccess;
import xyz.hustlytasker.tenant.access.EffectiveAccessService;
import xyz.hustlytasker.tenant.access.EffectivePermission;
import xyz.hustlytasker.tenant.access.PermissionSource;
import xyz.hustlytasker.tenant.access.ScopeSpec;
import xyz.hustlytasker.tenant.access.entity.MemberAccessDelegation;
import xyz.hustlytasker.tenant.access.entity.MemberAccessGrant;
import xyz.hustlytasker.tenant.access.entity.SupervisorManagedProject;
import xyz.hustlytasker.tenant.access.repository.MemberAccessDelegationRepository;
import xyz.hustlytasker.tenant.access.repository.MemberAccessGrantRepository;
import xyz.hustlytasker.tenant.access.repository.SupervisorManagedProjectRepository;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Loads the rows behind {@link AccessResolver} and resolves them — at read time, on every call (no cache across requests;
 * SPEC.md §3.2 "Revocation (P08)"). A delegated row costs one extra load of its delegation and its Supervisor's rows.
 */
@Service
@RequiredArgsConstructor
public class EffectiveAccessServiceImpl implements EffectiveAccessService {

    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceRepository workspaceRepository;
    private final MemberAccessGrantRepository grantRepository;
    private final MemberAccessDelegationRepository delegationRepository;
    private final SupervisorManagedProjectRepository managedProjectRepository;
    private final ClientRepository clientRepository;

    @Override
    @Transactional(readOnly = true)
    public EffectiveAccess effective(String userId, String workspaceId) {
        WorkspaceMember member = workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, workspaceId).orElse(null);
        if (member == null) {
            Map<AccessPermission, EffectivePermission> off = new EnumMap<>(AccessPermission.class);
            for (AccessPermission key : AccessPermission.values()) {
                off.put(key, new EffectivePermission(ScopeSpec.off(), PermissionSource.ROLE_DEFAULT));
            }
            return new EffectiveAccess(userId, workspaceId, null, off, Set.of());
        }
        Context context = context(workspaceId);
        AccessResolver.Subject subject = context.subject(member);
        return new EffectiveAccess(userId, workspaceId, member.getRole(),
                AccessResolver.resolve(subject, context::delegator, context.expander), subject.managedProjectIds());
    }

    /** Per-call loading context, shared with {@link MemberAccessAdminServiceImpl} (same package). */
    Context context(String workspaceId) {
        String profileId = workspaceRepository.findById(workspaceId).map(Workspace::getProfileId).orElse(null);
        return new Context(workspaceId, new ClientScopeExpander(clientRepository, profileId));
    }

    final class Context {
        final String workspaceId;
        final ClientScopeExpander clientScope;
        final AccessResolver.Expander expander;
        private final Map<String, AccessResolver.Delegator> delegators = new HashMap<>();

        Context(String workspaceId, ClientScopeExpander clientScope) {
            this.workspaceId = workspaceId;
            this.clientScope = clientScope;
            this.expander = clientScope::expand;
        }

        AccessResolver.Subject subject(WorkspaceMember member) {
            return new AccessResolver.Subject(member.getUserId(), member.getRole(),
                    grantRepository.findByWorkspaceIdAndUserId(workspaceId, member.getUserId()),
                    managedProjectRepository.findByWorkspaceIdAndUserId(workspaceId, member.getUserId()).stream()
                            .map(SupervisorManagedProject::getClientId).collect(Collectors.toSet()));
        }

        /** Subjects for many members at once (two queries for the whole list). */
        Map<String, AccessResolver.Subject> subjects(List<WorkspaceMember> members) {
            List<String> ids = members.stream().map(WorkspaceMember::getUserId).toList();
            Map<String, List<MemberAccessGrant>> grants = ids.isEmpty() ? Map.of()
                    : grantRepository.findByWorkspaceIdAndUserIdIn(workspaceId, ids).stream()
                    .collect(Collectors.groupingBy(MemberAccessGrant::getUserId));
            Map<String, Set<Integer>> managed = ids.isEmpty() ? Map.of()
                    : managedProjectRepository.findByWorkspaceIdAndUserIdIn(workspaceId, ids).stream()
                    .collect(Collectors.groupingBy(SupervisorManagedProject::getUserId,
                            Collectors.mapping(SupervisorManagedProject::getClientId, Collectors.toSet())));
            Map<String, AccessResolver.Subject> result = new HashMap<>();
            for (WorkspaceMember m : members) {
                result.put(m.getUserId(), new AccessResolver.Subject(m.getUserId(), m.getRole(),
                        grants.getOrDefault(m.getUserId(), List.of()), managed.getOrDefault(m.getUserId(), Set.of())));
            }
            return result;
        }

        /** A delegation (active or not) with its Supervisor's current rows; null when it does not exist here. */
        AccessResolver.Delegator delegator(String delegationId) {
            if (delegationId == null) {
                return null;
            }
            return delegators.computeIfAbsent(delegationId, id -> {
                MemberAccessDelegation delegation = delegationRepository.findById(id)
                        .filter(d -> Objects.equals(d.getWorkspaceId(), workspaceId)).orElse(null);
                if (delegation == null) {
                    return new AccessResolver.Delegator(null, null);
                }
                AccessResolver.Subject supervisor = workspaceMemberRepository
                        .findByUserIdAndWorkspaceId(delegation.getSupervisorUserId(), workspaceId)
                        .map(this::subject).orElse(null);
                return new AccessResolver.Delegator(delegation, supervisor);
            });
        }

        AccessResolver.Delegator delegatorOf(MemberAccessDelegation delegation, AccessResolver.Subject supervisor) {
            AccessResolver.Delegator d = new AccessResolver.Delegator(delegation, supervisor);
            delegators.put(delegation.getId(), d);
            return d;
        }

        Map<AccessPermission, EffectivePermission> resolve(AccessResolver.Subject subject) {
            return AccessResolver.resolve(subject, this::delegator, expander);
        }
    }
}
