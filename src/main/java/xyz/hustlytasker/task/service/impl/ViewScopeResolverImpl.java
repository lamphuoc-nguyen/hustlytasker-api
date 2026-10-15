package xyz.hustlytasker.task.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.task.entity.ProjectFolder;
import xyz.hustlytasker.task.repository.ProjectFolderRepository;
import xyz.hustlytasker.task.scope.MoneyVisibility;
import xyz.hustlytasker.task.scope.ResolvedViewScope;
import xyz.hustlytasker.task.scope.ViewKey;
import xyz.hustlytasker.task.scope.ViewLocation;
import xyz.hustlytasker.task.scope.ViewScopeResolver;
import xyz.hustlytasker.tenant.access.AccessMode;
import xyz.hustlytasker.tenant.access.AccessPermission;
import xyz.hustlytasker.tenant.access.EffectiveAccess;
import xyz.hustlytasker.tenant.access.EffectiveAccessService;
import xyz.hustlytasker.tenant.access.ScopeSpec;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * {@link ViewScopeResolver} over {@code tenant::access} (SPEC.md §3.2). Reads the caller's rows on every call — no cache
 * beyond the request (P08). The location is checked against the workspace (a subfolder) and its agency (a project) before it
 * is intersected, so an id of another workspace or agency answers exactly like a location outside the grant: 1615.
 */
@Service
@RequiredArgsConstructor
public class ViewScopeResolverImpl implements ViewScopeResolver {

    private static final String ACTIVE = "ACTIVE";

    private final WorkspaceAccessService workspaceAccessService;
    private final EffectiveAccessService effectiveAccessService;
    private final ProjectFolderRepository projectFolderRepository;
    private final ClientRepository clientRepository;
    private final WorkspaceRepository workspaceRepository;

    @Override
    @Transactional(readOnly = true)
    public ResolvedViewScope resolve(String callerUserId, String workspaceId, ViewKey view, ViewLocation location) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.MEMBER);
        EffectiveAccess access = effectiveAccessService.effective(callerUserId, workspaceId);
        ScopeSpec grant = access.scope(permissionOf(view));
        if (grant.isOff()) {
            throw notPermitted();
        }

        ViewLocation loc = location == null ? ViewLocation.none() : location;
        String folderId = loc.projectFolderId();
        Integer locationClientId = loc.clientId();
        if (folderId != null) {
            // A subfolder pins its project. Another workspace's folder, or an unknown id: the same 1615 as "outside the grant".
            ProjectFolder folder = projectFolderRepository.findByIdAndWorkspaceId(folderId, workspaceId)
                    .orElseThrow(ViewScopeResolverImpl::notPermitted);
            if (locationClientId != null && !expandLocation(workspaceId, locationClientId).contains(folder.getClientId())) {
                throw notPermitted();
            }
            locationClientId = folder.getClientId();
        }
        Set<Integer> locationClients = locationClientId == null ? null : expandLocation(workspaceId, locationClientId);

        MoneyVisibility money = moneyOf(access, callerUserId);
        Set<Integer> grantClients = grant.clientIds();
        return switch (grant.mode()) {
            case WORKSPACE -> new ResolvedViewScope(workspaceId, locationClients == null, locationClients, null, folderId, money);
            case PROJECTS -> {
                Set<Integer> bound = intersect(grantClients, locationClients);
                if (bound.isEmpty()) {
                    throw notPermitted();
                }
                yield new ResolvedViewScope(workspaceId, false, bound, null, folderId, money);
            }
            case OWN -> {
                if (grantClients == null) {
                    // Every own task; the location narrows it (an empty result is an empty list, not an error).
                    yield new ResolvedViewScope(workspaceId, locationClients == null, locationClients, callerUserId,
                            folderId, money);
                }
                Set<Integer> bound = intersect(grantClients, locationClients);
                if (bound.isEmpty()) {
                    throw notPermitted();
                }
                yield new ResolvedViewScope(workspaceId, false, bound, callerUserId, folderId, money);
            }
            case OFF -> throw notPermitted();
        };
    }

    @Override
    @Transactional(readOnly = true)
    public MoneyVisibility money(String callerUserId, String workspaceId) {
        return moneyOf(effectiveAccessService.effective(callerUserId, workspaceId), callerUserId);
    }

    @Override
    @Transactional(readOnly = true)
    public void requireWorkspaceMoney(String callerUserId, String workspaceId) {
        EffectiveAccess access = effectiveAccessService.effective(callerUserId, workspaceId);
        if (access.scope(AccessPermission.VIEW_MONEY).mode() != AccessMode.WORKSPACE) {
            throw notPermitted();
        }
    }

    static AccessPermission permissionOf(ViewKey view) {
        return switch (view) {
            case WORKLOAD -> AccessPermission.VIEW_WORKLOAD;
            case CALENDAR -> AccessPermission.VIEW_CALENDAR;
            case ANALYTICS -> AccessPermission.VIEW_ANALYTICS;
        };
    }

    static MoneyVisibility moneyOf(EffectiveAccess access, String callerUserId) {
        ScopeSpec money = access.scope(AccessPermission.VIEW_MONEY);
        return switch (money.mode()) {
            case WORKSPACE -> MoneyVisibility.workspace(callerUserId);
            case PROJECTS -> MoneyVisibility.projects(callerUserId, money.clientIds());
            // OWN is refused for money on write (1611); read defensively as nothing.
            case OWN, OFF -> MoneyVisibility.none(callerUserId);
        };
    }

    /** The project being viewed plus, for a root brand, its active sub-projects — as TaskServiceImpl.clientScope does. */
    private Set<Integer> expandLocation(String workspaceId, Integer clientId) {
        String profileId = workspaceRepository.findById(workspaceId).map(Workspace::getProfileId).orElse(null);
        if (profileId == null) {
            throw notPermitted();
        }
        Client client = clientRepository.findByIdAndProfileId(clientId, profileId).orElseThrow(ViewScopeResolverImpl::notPermitted);
        Set<Integer> ids = new LinkedHashSet<>();
        ids.add(client.getId());
        if (client.getParentId() == null) {
            clientRepository.findByProfileIdAndParentIdAndStatus(profileId, client.getId(), ACTIVE)
                    .forEach(child -> ids.add(child.getId()));
        }
        return ids;
    }

    private static Set<Integer> intersect(Set<Integer> grant, Set<Integer> location) {
        if (location == null) {
            return grant == null ? Set.of() : grant;
        }
        if (grant == null) {
            return location;
        }
        Set<Integer> result = new LinkedHashSet<>(grant);
        result.retainAll(location);
        return result;
    }

    private static AppException notPermitted() {
        return new AppException(ErrorCode.VIEW_NOT_PERMITTED);
    }
}
