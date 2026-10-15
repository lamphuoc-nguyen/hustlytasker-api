package xyz.hustlytasker.tenant.access.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.access.AccessMode;
import xyz.hustlytasker.tenant.access.AccessPermission;
import xyz.hustlytasker.tenant.access.EffectivePermission;
import xyz.hustlytasker.tenant.access.ScopeSpec;
import xyz.hustlytasker.tenant.access.dto.request.SetDelegationRequest;
import xyz.hustlytasker.tenant.access.dto.request.SetManagedProjectsRequest;
import xyz.hustlytasker.tenant.access.dto.request.SetMemberAccessRequest;
import xyz.hustlytasker.tenant.access.dto.response.AccessGrantRowView;
import xyz.hustlytasker.tenant.access.dto.response.AccessPermissionView;
import xyz.hustlytasker.tenant.access.dto.response.DelegationView;
import xyz.hustlytasker.tenant.access.dto.response.MemberAccessResponse;
import xyz.hustlytasker.tenant.access.dto.response.MemberPermissionView;
import xyz.hustlytasker.tenant.access.dto.response.MyAccessResponse;
import xyz.hustlytasker.tenant.access.entity.GrantSource;
import xyz.hustlytasker.tenant.access.entity.MemberAccessChange;
import xyz.hustlytasker.tenant.access.entity.MemberAccessDelegation;
import xyz.hustlytasker.tenant.access.entity.MemberAccessGrant;
import xyz.hustlytasker.tenant.access.entity.SupervisorManagedProject;
import xyz.hustlytasker.tenant.access.repository.MemberAccessChangeRepository;
import xyz.hustlytasker.tenant.access.repository.MemberAccessDelegationRepository;
import xyz.hustlytasker.tenant.access.repository.MemberAccessGrantRepository;
import xyz.hustlytasker.tenant.access.repository.SupervisorManagedProjectRepository;
import xyz.hustlytasker.tenant.access.service.MemberAccessAdminService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** See {@link MemberAccessAdminService}. SPEC.md §2.1 / §3.1, round R0. */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemberAccessAdminServiceImpl implements MemberAccessAdminService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");

    /** One admin-log row per access change (the agency audit-log page lists it; before/after hold ids only). */
    static final String AUDIT_ACTION = "member.access_changed";
    static final String AUDIT_TARGET_TYPE = "MemberAccess";

    private static final Set<GrantSource> OWNER_SLOT = EnumSet.of(GrantSource.OWNER_DIRECT, GrantSource.MIGRATION);
    private static final Set<GrantSource> DELEGATED_SLOT = EnumSet.of(GrantSource.DELEGATED);

    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final MemberAccessGrantRepository grantRepository;
    private final MemberAccessDelegationRepository delegationRepository;
    private final SupervisorManagedProjectRepository managedProjectRepository;
    private final MemberAccessChangeRepository changeRepository;
    private final EffectiveAccessServiceImpl effectiveAccessService;
    private final ProfileQuotaPort profileQuotaPort;
    private final AuditPort tenantAuditPort;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    // ------------------------------------------------------------------------------------------------------------ reads

    @Override
    @Transactional(readOnly = true)
    public MyAccessResponse myAccess(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        WorkspaceMember caller = loadMember(callerUserId, workspaceId, ErrorCode.WORKSPACE_ACCESS_DENIED);
        EffectiveAccessServiceImpl.Context ctx = effectiveAccessService.context(workspaceId);
        AccessResolver.Subject subject = ctx.subject(caller);
        Map<AccessPermission, EffectivePermission> effective = ctx.resolve(subject);

        Map<String, AccessPermissionView> permissions = new LinkedHashMap<>();
        for (AccessPermission key : AccessPermission.values()) {
            permissions.put(key.name(), effectiveView(effective.get(key)));
        }
        MemberAccessDelegation delegation = caller.getRole() == WorkspaceRole.ADMIN
                ? delegationRepository.findByWorkspaceIdAndSupervisorUserIdAndRevokedAtIsNull(workspaceId, callerUserId).orElse(null)
                : null;
        return MyAccessResponse.builder()
                .role(caller.getRole())
                .businessRole(businessRole(caller.getRole()))
                .permissions(permissions)
                .managedProjectIds(sorted(subject.managedProjectIds()))
                .delegation(delegationView(delegation))
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<MemberAccessResponse> listMembers(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        WorkspaceMember caller = loadMember(callerUserId, workspaceId, ErrorCode.WORKSPACE_ACCESS_DENIED);
        List<WorkspaceMember> members = workspaceMemberRepository.findByWorkspaceId(workspaceId);
        Set<AccessPermission> keys = EnumSet.allOf(AccessPermission.class);
        boolean ownerView = caller.getRole() == WorkspaceRole.OWNER;
        if (!ownerView) {
            // A Supervisor sees only their delegated editor population, and only the keys they may grant.
            MemberAccessDelegation delegation = activeDelegationOrDeny(workspaceId, callerUserId);
            members = members.stream()
                    .filter(m -> m.getRole() == WorkspaceRole.MEMBER && delegation.coversEditor(m.getUserId()))
                    .toList();
            keys = delegation.permissions();
        }
        EffectiveAccessServiceImpl.Context ctx = effectiveAccessService.context(workspaceId);
        Map<String, AccessResolver.Subject> subjects = ctx.subjects(members);
        Map<String, User> users = usersById(members.stream().map(WorkspaceMember::getUserId).toList());
        Map<String, MemberAccessDelegation> delegations = ownerView ? activeDelegations(workspaceId, members) : Map.of();

        List<MemberAccessResponse> result = new ArrayList<>();
        for (WorkspaceMember m : members) {
            result.add(toResponse(ctx, subjects.get(m.getUserId()), users.get(m.getUserId()), keys, ownerView,
                    delegations.get(m.getUserId())));
        }
        result.sort(Comparator.comparing((MemberAccessResponse r) -> r.getRole().ordinal())
                .thenComparing(r -> r.getName() == null ? "" : r.getName().toLowerCase(java.util.Locale.ROOT)));
        return result;
    }

    // ------------------------------------------------------------------------------------------------------------ grants

    @Override
    @Transactional
    public MemberAccessResponse setGrant(String callerUserId, String workspaceId, String targetUserId, String permission,
                                         SetMemberAccessRequest request) {
        WriteContext write = beginWrite(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        AccessPermission key = AccessPermission.parse(permission).orElseThrow(() -> invalid("unknown permission"));
        EffectiveAccessServiceImpl.Context ctx = effectiveAccessService.context(workspaceId);
        RequestedGrant requested = parseGrant(key, request, ctx);
        WorkspaceMember target = loadTarget(write, targetUserId);
        LocalDateTime now = LocalDateTime.now(clock);

        MemberAccessGrant before;
        MemberAccessGrant row;
        if (write.caller().getRole() == WorkspaceRole.OWNER) {
            row = grantRepository.findByWorkspaceIdAndUserIdAndPermissionAndSourceIn(workspaceId, targetUserId, key, OWNER_SLOT)
                    .orElse(null);
            before = copy(row);
            row = upsert(row, workspaceId, targetUserId, key, requested, GrantSource.OWNER_DIRECT, null, callerUserId, now);
        } else {
            MemberAccessDelegation delegation = checkDelegatedWrite(write, ctx, target, key);
            ScopeSpec asked = requested.scope(key, targetUserId, ctx.expander);
            if (!asked.isWithin(AccessResolver.ceiling(delegation, key, ctx.expander))) {
                throw denied("beyond the delegation ceiling");
            }
            AccessResolver.Subject self = ctx.subject(write.caller());
            if (!asked.isWithin(AccessResolver.baseScope(self, key, ctx.expander))) {
                throw denied("beyond the supervisor's own scope");
            }
            row = grantRepository.findByWorkspaceIdAndUserIdAndPermissionAndSourceIn(workspaceId, targetUserId, key, DELEGATED_SLOT)
                    .orElse(null);
            if (row != null && !Objects.equals(row.getDelegationId(), delegation.getId()) && isActiveDelegation(row.getDelegationId())) {
                throw denied("another supervisor's delegated row");
            }
            before = copy(row);
            row = upsert(row, workspaceId, targetUserId, key, requested, GrantSource.DELEGATED, delegation.getId(), callerUserId, now);
        }
        grantRepository.save(row);
        record(write, targetUserId, MemberAccessChange.GRANT_SET, grantJson(before), grantJson(row), now);
        return toResponseFor(write, ctx, target);
    }

    @Override
    @Transactional
    public MemberAccessResponse resetGrant(String callerUserId, String workspaceId, String targetUserId, String permission) {
        WriteContext write = beginWrite(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        AccessPermission key = AccessPermission.parse(permission).orElseThrow(() -> invalid("unknown permission"));
        EffectiveAccessServiceImpl.Context ctx = effectiveAccessService.context(workspaceId);
        WorkspaceMember target = loadTarget(write, targetUserId);
        LocalDateTime now = LocalDateTime.now(clock);

        MemberAccessGrant row;
        if (write.caller().getRole() == WorkspaceRole.OWNER) {
            // "Use role default" = no Owner-slot row (P03). A delegated row, if any, is left as it is.
            row = grantRepository.findByWorkspaceIdAndUserIdAndPermissionAndSourceIn(workspaceId, targetUserId, key, OWNER_SLOT)
                    .orElse(null);
        } else {
            MemberAccessDelegation delegation = checkDelegatedWrite(write, ctx, target, key);
            row = grantRepository.findByWorkspaceIdAndUserIdAndPermissionAndSourceIn(workspaceId, targetUserId, key, DELEGATED_SLOT)
                    .orElse(null);
            if (row != null && !Objects.equals(row.getDelegationId(), delegation.getId()) && isActiveDelegation(row.getDelegationId())) {
                throw denied("another supervisor's delegated row");
            }
        }
        if (row != null) {
            String before = grantJson(row);
            grantRepository.delete(row);
            grantRepository.flush();
            record(write, targetUserId, MemberAccessChange.GRANT_RESET, before, null, now);
        }
        return toResponseFor(write, ctx, target);
    }

    // ------------------------------------------------------------------------------------------------- managed projects

    @Override
    @Transactional
    public MemberAccessResponse setManagedProjects(String callerUserId, String workspaceId, String targetUserId,
                                                   SetManagedProjectsRequest request) {
        WriteContext write = beginWrite(callerUserId, workspaceId, WorkspaceRole.OWNER);
        EffectiveAccessServiceImpl.Context ctx = effectiveAccessService.context(workspaceId);
        Set<Integer> wanted = new TreeSet<>(cleanIds(request == null ? null : request.getClientIds()));
        if (!ctx.clientScope.allInProfile(wanted)) {
            throw invalid("project outside the profile");
        }
        WorkspaceMember target = loadTarget(write, targetUserId);
        if (target.getRole() != WorkspaceRole.ADMIN) {
            throw new AppException(ErrorCode.MEMBER_ACCESS_TARGET_INVALID, "managed projects are for supervisors");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        List<SupervisorManagedProject> current = managedProjectRepository.findByWorkspaceIdAndUserId(workspaceId, targetUserId);
        Set<Integer> before = current.stream().map(SupervisorManagedProject::getClientId).collect(Collectors.toCollection(TreeSet::new));
        if (!before.equals(wanted)) {
            managedProjectRepository.deleteAll(current.stream().filter(p -> !wanted.contains(p.getClientId())).toList());
            managedProjectRepository.flush();
            for (Integer clientId : wanted) {
                if (!before.contains(clientId)) {
                    managedProjectRepository.save(SupervisorManagedProject.builder().workspaceId(workspaceId)
                            .userId(targetUserId).clientId(clientId).assignedById(callerUserId).createdAt(now).build());
                }
            }
            managedProjectRepository.flush();
            record(write, targetUserId, MemberAccessChange.SCOPE_SET, json(Map.of("managedProjectIds", before)),
                    json(Map.of("managedProjectIds", wanted)), now);
        }
        return toResponseFor(write, ctx, target);
    }

    // ------------------------------------------------------------------------------------------------------- delegation

    @Override
    @Transactional
    public MemberAccessResponse setDelegation(String callerUserId, String workspaceId, String targetUserId,
                                              SetDelegationRequest request) {
        WriteContext write = beginWrite(callerUserId, workspaceId, WorkspaceRole.OWNER);
        EffectiveAccessServiceImpl.Context ctx = effectiveAccessService.context(workspaceId);
        if (request == null) {
            throw delegationInvalid("empty body");
        }
        Set<AccessPermission> keys = EnumSet.noneOf(AccessPermission.class);
        if (request.getAllowedPermissions() == null || request.getAllowedPermissions().isEmpty()) {
            throw delegationInvalid("no permission to delegate");
        }
        for (String raw : request.getAllowedPermissions()) {
            keys.add(AccessPermission.parse(raw).orElseThrow(() -> delegationInvalid("unknown permission")));
        }
        AccessMode maxMode = AccessMode.parse(request.getMaxMode())
                .filter(m -> m != AccessMode.OFF)
                .orElseThrow(() -> delegationInvalid("maxMode must be OWN, PROJECTS or WORKSPACE"));
        Set<Integer> clientIds = new TreeSet<>(cleanIds(request.getClientIds()));
        if (maxMode == AccessMode.PROJECTS && clientIds.isEmpty()) {
            throw delegationInvalid("PROJECTS needs at least one project");
        }
        if (maxMode != AccessMode.PROJECTS && !clientIds.isEmpty()) {
            throw delegationInvalid("projects only go with PROJECTS");
        }
        if (!ctx.clientScope.allInProfile(clientIds)) {
            throw invalid("project outside the profile");
        }
        boolean allEditors = Boolean.TRUE.equals(request.getAllEditors());
        Set<String> editors = new TreeSet<>();
        if (!allEditors) {
            if (request.getEditorUserIds() != null) {
                request.getEditorUserIds().stream().filter(Objects::nonNull).forEach(editors::add);
            }
            if (editors.isEmpty()) {
                throw delegationInvalid("no editor in the population");
            }
            Map<String, WorkspaceRole> roles = workspaceMemberRepository.findByWorkspaceId(workspaceId).stream()
                    .collect(Collectors.toMap(WorkspaceMember::getUserId, WorkspaceMember::getRole, (a, b) -> a));
            if (editors.stream().anyMatch(id -> roles.get(id) != WorkspaceRole.MEMBER)) {
                throw delegationInvalid("every editor must be a MEMBER of this workspace");
            }
        }
        WorkspaceMember target = loadTarget(write, targetUserId);
        if (target.getRole() != WorkspaceRole.ADMIN) {
            throw new AppException(ErrorCode.MEMBER_ACCESS_TARGET_INVALID, "delegation is for supervisors");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        MemberAccessDelegation delegation = delegationRepository
                .findByWorkspaceIdAndSupervisorUserIdAndRevokedAtIsNull(workspaceId, targetUserId).orElse(null);
        String before = delegationJson(delegation);
        if (delegation == null) {
            delegation = MemberAccessDelegation.builder().id(UUID.randomUUID().toString()).workspaceId(workspaceId)
                    .supervisorUserId(targetUserId).createdAt(now).build();
        }
        delegation.assignPermissions(keys);
        delegation.setMaxMode(maxMode);
        delegation.setAllEditors(allEditors);
        delegation.getClientIds().clear();
        delegation.getClientIds().addAll(clientIds);
        delegation.getEditorUserIds().clear();
        delegation.getEditorUserIds().addAll(editors);
        delegation.setGrantedById(callerUserId);
        delegation.setUpdatedAt(now);
        delegationRepository.saveAndFlush(delegation);
        record(write, targetUserId, MemberAccessChange.DELEGATION_SET, before, delegationJson(delegation), now);
        return toResponseFor(write, ctx, target);
    }

    @Override
    @Transactional
    public MemberAccessResponse revokeDelegation(String callerUserId, String workspaceId, String targetUserId) {
        WriteContext write = beginWrite(callerUserId, workspaceId, WorkspaceRole.OWNER);
        EffectiveAccessServiceImpl.Context ctx = effectiveAccessService.context(workspaceId);
        WorkspaceMember target = loadTarget(write, targetUserId);
        revokeActiveDelegation(write, targetUserId, LocalDateTime.now(clock));
        return toResponseFor(write, ctx, target);
    }

    @Override
    @Transactional
    public void onRoleChanged(String actorUserId, String workspaceId, String targetUserId, WorkspaceRole newRole) {
        if (newRole != WorkspaceRole.MEMBER) {
            return; // MEMBER→ADMIN keeps their grants; →OWNER makes them irrelevant (rule 2) but keeps them.
        }
        Workspace workspace = workspaceRepository.findById(workspaceId).orElse(null);
        if (workspace == null) {
            return;
        }
        WriteContext write = new WriteContext(workspace, null, actorUserId);
        LocalDateTime now = LocalDateTime.now(clock);
        revokeActiveDelegation(write, targetUserId, now);
        // V89 MIGRATION rows mean "what this ADMIN saw on the seed date"; they mean nothing for an Editor and would
        // otherwise survive the demotion (rule 3 applies an Owner-slot row whatever the role). OWNER_DIRECT rows are the
        // Owner's explicit per-person decision and are kept.
        for (MemberAccessGrant row : grantRepository.findByWorkspaceIdAndUserId(workspaceId, targetUserId)) {
            if (row.getSource() == GrantSource.MIGRATION) {
                String before = grantJson(row);
                grantRepository.delete(row);
                grantRepository.flush();
                record(write, targetUserId, MemberAccessChange.GRANT_RESET, before, null, now);
            }
        }
        List<SupervisorManagedProject> managed = managedProjectRepository.findByWorkspaceIdAndUserId(workspaceId, targetUserId);
        if (!managed.isEmpty()) {
            Set<Integer> before = managed.stream().map(SupervisorManagedProject::getClientId).collect(Collectors.toCollection(TreeSet::new));
            managedProjectRepository.deleteAll(managed);
            managedProjectRepository.flush();
            record(write, targetUserId, MemberAccessChange.SCOPE_SET, json(Map.of("managedProjectIds", before)),
                    json(Map.of("managedProjectIds", List.of())), now);
        }
    }

    // ----------------------------------------------------------------------------------------------------------- guards

    /** Caller, workspace and the write gates, in the order of the settings writes: access (generic) → ACTIVE → plan lock. */
    private WriteContext beginWrite(String callerUserId, String workspaceId, WorkspaceRole minRole) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, minRole);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        profileQuotaPort.assertWriteAllowed(workspace.getProfileId());
        WorkspaceMember caller = loadMember(callerUserId, workspaceId, ErrorCode.WORKSPACE_ACCESS_DENIED);
        return new WriteContext(workspace, caller, callerUserId);
    }

    /** 1612: not a member, an OWNER (never narrowed), or the caller themself (no self-grant). */
    private WorkspaceMember loadTarget(WriteContext write, String targetUserId) {
        if (targetUserId == null || targetUserId.equals(write.callerUserId())) {
            throw new AppException(ErrorCode.MEMBER_ACCESS_TARGET_INVALID);
        }
        WorkspaceMember target = workspaceMemberRepository.findByUserIdAndWorkspaceId(targetUserId, write.workspace().getId())
                .orElseThrow(() -> new AppException(ErrorCode.MEMBER_ACCESS_TARGET_INVALID));
        if (target.getRole() == WorkspaceRole.OWNER) {
            throw new AppException(ErrorCode.MEMBER_ACCESS_TARGET_INVALID);
        }
        return target;
    }

    /**
     * 1613 for a Supervisor's write: they need an active delegation that delegates {@code key}, and the target must be an
     * Editor of its population. The ceiling and own-scope checks follow in the caller (they need the requested scope).
     */
    private MemberAccessDelegation checkDelegatedWrite(WriteContext write, EffectiveAccessServiceImpl.Context ctx,
                                                       WorkspaceMember target, AccessPermission key) {
        MemberAccessDelegation delegation = activeDelegationOrDeny(write.workspace().getId(), write.callerUserId());
        if (target.getRole() != WorkspaceRole.MEMBER) {
            throw denied("target is not an editor");
        }
        if (!delegation.coversEditor(target.getUserId())) {
            throw denied("target outside the delegated editor group");
        }
        if (!delegation.permissions().contains(key)) {
            throw denied("permission not delegated");
        }
        ctx.delegatorOf(delegation, ctx.subject(write.caller()));
        return delegation;
    }

    private MemberAccessDelegation activeDelegationOrDeny(String workspaceId, String supervisorUserId) {
        return delegationRepository.findByWorkspaceIdAndSupervisorUserIdAndRevokedAtIsNull(workspaceId, supervisorUserId)
                .orElseThrow(() -> denied("no active delegation"));
    }

    private boolean isActiveDelegation(String delegationId) {
        return delegationId != null && delegationRepository.findById(delegationId).map(MemberAccessDelegation::isActive).orElse(false);
    }

    private void revokeActiveDelegation(WriteContext write, String supervisorUserId, LocalDateTime now) {
        String workspaceId = write.workspace().getId();
        delegationRepository.findByWorkspaceIdAndSupervisorUserIdAndRevokedAtIsNull(workspaceId, supervisorUserId)
                .ifPresent(delegation -> {
                    String before = delegationJson(delegation);
                    delegation.setRevokedAt(now);
                    delegation.setUpdatedAt(now);
                    delegationRepository.saveAndFlush(delegation);
                    record(write, supervisorUserId, MemberAccessChange.DELEGATION_REVOKED, before, null, now);
                });
    }

    /** The request as a validated (mode, stored list): 1611 for an unknown mode, OWN on money/edits, a bad project list. */
    private RequestedGrant parseGrant(AccessPermission key, SetMemberAccessRequest request,
                                      EffectiveAccessServiceImpl.Context ctx) {
        if (request == null) {
            throw invalid("empty body");
        }
        AccessMode mode = AccessMode.parse(request.getMode()).orElseThrow(() -> invalid("unknown mode"));
        if (!key.allows(mode)) {
            throw invalid("OWN is for the three views only");
        }
        Set<Integer> clientIds = new TreeSet<>(cleanIds(request.getClientIds()));
        if (mode == AccessMode.PROJECTS) {
            if (clientIds.isEmpty()) {
                throw invalid("PROJECTS needs at least one project");
            }
            if (!ctx.clientScope.allInProfile(clientIds)) {
                throw invalid("project outside the profile");
            }
        } else if (!clientIds.isEmpty()) {
            throw invalid("projects only go with PROJECTS");
        }
        return new RequestedGrant(mode, clientIds);
    }

    // ---------------------------------------------------------------------------------------------------------- mapping

    private MemberAccessResponse toResponseFor(WriteContext write, EffectiveAccessServiceImpl.Context ctx, WorkspaceMember target) {
        boolean ownerView = write.caller().getRole() == WorkspaceRole.OWNER;
        Set<AccessPermission> keys = EnumSet.allOf(AccessPermission.class);
        if (!ownerView) {
            keys = activeDelegationOrDeny(write.workspace().getId(), write.callerUserId()).permissions();
        }
        MemberAccessDelegation delegation = ownerView
                ? delegationRepository.findByWorkspaceIdAndSupervisorUserIdAndRevokedAtIsNull(write.workspace().getId(),
                target.getUserId()).orElse(null)
                : null;
        User user = userRepository.findById(target.getUserId()).orElse(null);
        return toResponse(ctx, ctx.subject(target), user, keys, ownerView, delegation);
    }

    private MemberAccessResponse toResponse(EffectiveAccessServiceImpl.Context ctx, AccessResolver.Subject subject, User user,
                                            Set<AccessPermission> keys, boolean ownerView, MemberAccessDelegation delegation) {
        Map<AccessPermission, EffectivePermission> effective = ctx.resolve(subject);
        Map<String, MemberPermissionView> permissions = new LinkedHashMap<>();
        for (AccessPermission key : AccessPermission.values()) {
            if (!keys.contains(key)) {
                continue;
            }
            EffectivePermission e = effective.get(key);
            MemberAccessGrant ownerRow = subject.ownerRow(key);
            MemberAccessGrant delegatedRow = subject.delegatedRow(key);
            Boolean delegatedActive = delegatedRow == null ? null
                    : AccessResolver.delegationApplies(subject, key, ctx.delegator(delegatedRow.getDelegationId()));
            permissions.put(key.name(), MemberPermissionView.builder()
                    .mode(e.mode().name())
                    .clientIds(sorted(e.scope().clientIds()))
                    .source(e.source().name())
                    .ownerRow(rowView(ownerRow, null))
                    .delegatedRow(rowView(delegatedRow, delegatedActive))
                    .build());
        }
        return MemberAccessResponse.builder()
                .userId(subject.userId())
                .name(user == null ? null : (user.getDisplayName() != null && !user.getDisplayName().isBlank()
                        ? user.getDisplayName() : user.getUsername()))
                .username(user == null ? null : user.getUsername())
                .avatarUrl(user == null ? null : user.getAvatarUrl())
                .role(subject.role())
                .businessRole(businessRole(subject.role()))
                .permissions(permissions)
                .managedProjectIds(ownerView ? sorted(subject.managedProjectIds()) : List.of())
                .delegation(ownerView ? delegationView(delegation) : null)
                .build();
    }

    private static AccessPermissionView effectiveView(EffectivePermission e) {
        return AccessPermissionView.builder()
                .mode(e.mode().name())
                .clientIds(sorted(e.scope().clientIds()))
                .source(e.source().name())
                .build();
    }

    private static AccessGrantRowView rowView(MemberAccessGrant row, Boolean active) {
        if (row == null) {
            return null;
        }
        return AccessGrantRowView.builder()
                .mode(row.getMode().name())
                .clientIds(sorted(row.getClientIds()))
                .source(row.getSource().name())
                .grantedById(row.getGrantedById())
                .delegationId(row.getDelegationId())
                .active(active)
                .updatedAt(row.getUpdatedAt())
                .build();
    }

    private static DelegationView delegationView(MemberAccessDelegation d) {
        if (d == null || !d.isActive()) {
            return null;
        }
        return DelegationView.builder()
                .id(d.getId())
                .allowedPermissions(d.permissions().stream().map(Enum::name).toList())
                .maxMode(d.getMaxMode().name())
                .clientIds(sorted(d.getClientIds()))
                .allEditors(d.isAllEditors())
                .editorUserIds(d.getEditorUserIds().stream().sorted().toList())
                .grantedById(d.getGrantedById())
                .updatedAt(d.getUpdatedAt())
                .build();
    }

    static String businessRole(WorkspaceRole role) {
        if (role == null) {
            return null;
        }
        return switch (role) {
            case OWNER -> "OWNER";
            case ADMIN -> "SUPERVISOR";
            case MEMBER -> "EDITOR";
        };
    }

    private Map<String, MemberAccessDelegation> activeDelegations(String workspaceId, List<WorkspaceMember> members) {
        Map<String, MemberAccessDelegation> result = new LinkedHashMap<>();
        for (WorkspaceMember m : members) {
            if (m.getRole() == WorkspaceRole.ADMIN) {
                delegationRepository.findByWorkspaceIdAndSupervisorUserIdAndRevokedAtIsNull(workspaceId, m.getUserId())
                        .ifPresent(d -> result.put(m.getUserId(), d));
            }
        }
        return result;
    }

    private Map<String, User> usersById(Collection<String> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return userRepository.findAllById(ids).stream().collect(Collectors.toMap(User::getId, Function.identity(), (a, b) -> a));
    }

    private WorkspaceMember loadMember(String userId, String workspaceId, ErrorCode missing) {
        return workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, workspaceId)
                .orElseThrow(() -> new AppException(missing));
    }

    // --------------------------------------------------------------------------------------------------------- writing

    private MemberAccessGrant upsert(MemberAccessGrant row, String workspaceId, String userId, AccessPermission key,
                                     RequestedGrant requested, GrantSource source, String delegationId, String grantedById,
                                     LocalDateTime now) {
        if (row == null) {
            row = MemberAccessGrant.builder().id(UUID.randomUUID().toString()).workspaceId(workspaceId).userId(userId)
                    .permission(key).createdAt(now).build();
        }
        row.setMode(requested.mode());
        row.setSource(source);
        row.setDelegationId(delegationId);
        row.setGrantedById(grantedById);
        row.getClientIds().clear();
        row.getClientIds().addAll(requested.clientIds());
        row.setUpdatedAt(now);
        return row;
    }

    /** A detached snapshot of a row before it is changed (for the change log's "before"). */
    private static MemberAccessGrant copy(MemberAccessGrant row) {
        if (row == null) {
            return null;
        }
        return MemberAccessGrant.builder().permission(row.getPermission()).mode(row.getMode()).source(row.getSource())
                .delegationId(row.getDelegationId()).clientIds(new HashSet<>(row.getClientIds())).build();
    }

    private void record(WriteContext write, String targetUserId, String kind, String before, String after, LocalDateTime now) {
        String workspaceId = write.workspace().getId();
        changeRepository.save(MemberAccessChange.builder().id(UUID.randomUUID().toString()).workspaceId(workspaceId)
                .actorUserId(write.callerUserId()).targetUserId(targetUserId).kind(kind).before(before).after(after)
                .createdAt(now).build());
        AUDIT_LOG.info("event=MEMBER_ACCESS_CHANGED kind={} workspaceId={} targetUserId={} by callerId={}", kind, workspaceId,
                targetUserId, write.callerUserId());
        try {
            Map<String, Object> beforeData = new LinkedHashMap<>();
            beforeData.put("kind", kind);
            beforeData.put("targetUserId", targetUserId);
            beforeData.put("value", before);
            Map<String, Object> afterData = new LinkedHashMap<>(beforeData);
            afterData.put("value", after);
            tenantAuditPort.record(workspaceId, write.workspace().getProfileId(), write.callerUserId(), AUDIT_ACTION,
                    AUDIT_TARGET_TYPE, targetUserId, beforeData, afterData);
        } catch (RuntimeException e) {
            // Best-effort (AuditLogService rule (a)): the MemberAccessChange row above still tells the story.
            log.warn("tenant.member_access.audit_write_failed kind={} workspaceId={} targetUserId={}", kind, workspaceId,
                    targetUserId, e);
        }
    }

    private String grantJson(MemberAccessGrant row) {
        if (row == null) {
            return null;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("permission", row.getPermission().name());
        data.put("mode", row.getMode().name());
        data.put("source", row.getSource().name());
        data.put("clientIds", sorted(row.getClientIds()));
        if (row.getDelegationId() != null) {
            data.put("delegationId", row.getDelegationId());
        }
        return json(data);
    }

    private String delegationJson(MemberAccessDelegation d) {
        if (d == null) {
            return null;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("allowedPermissions", d.permissions().stream().map(Enum::name).toList());
        data.put("maxMode", d.getMaxMode() == null ? null : d.getMaxMode().name());
        data.put("clientIds", sorted(d.getClientIds()));
        data.put("allEditors", d.isAllEditors());
        data.put("editorUserIds", d.getEditorUserIds().stream().sorted().toList());
        return json(data);
    }

    private String json(Object value) {
        return objectMapper.writeValueAsString(value);
    }

    private static List<Integer> sorted(Collection<Integer> ids) {
        return ids == null ? List.of() : ids.stream().filter(Objects::nonNull).sorted().toList();
    }

    private static List<Integer> cleanIds(List<Integer> ids) {
        return ids == null ? List.of() : ids.stream().filter(Objects::nonNull).toList();
    }

    private static AppException invalid(String detail) {
        return new AppException(ErrorCode.MEMBER_ACCESS_INVALID, detail);
    }

    private static AppException denied(String detail) {
        return new AppException(ErrorCode.MEMBER_ACCESS_DELEGATION_DENIED, detail);
    }

    private static AppException delegationInvalid(String detail) {
        return new AppException(ErrorCode.MEMBER_ACCESS_DELEGATION_INVALID, detail);
    }

    /** The caller of a write and the workspace it targets ({@code caller} is null for the role-change hook). */
    private record WriteContext(Workspace workspace, WorkspaceMember caller, String callerUserId) {
    }

    /** A validated request: the mode and the stored project list (non-empty only for PROJECTS). */
    private record RequestedGrant(AccessMode mode, Set<Integer> clientIds) {
        ScopeSpec scope(AccessPermission key, String viewer, AccessResolver.Expander expander) {
            return switch (mode) {
                case OFF -> ScopeSpec.off();
                case OWN -> key.allowsOwn() ? ScopeSpec.own(viewer, null) : ScopeSpec.off();
                case PROJECTS -> ScopeSpec.projects(expander.apply(clientIds));
                case WORKSPACE -> ScopeSpec.workspace();
            };
        }
    }
}
