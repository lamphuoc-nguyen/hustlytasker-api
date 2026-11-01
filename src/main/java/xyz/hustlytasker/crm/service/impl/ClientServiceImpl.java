package xyz.hustlytasker.crm.service.impl;

import xyz.hustlytasker.billing.service.EntitlementsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.client.service.ClientAdminService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.dto.request.MoveClientRequest;
import xyz.hustlytasker.crm.dto.request.RenameClientRequest;
import xyz.hustlytasker.crm.dto.request.SetClientAcceptsRequestsRequest;
import xyz.hustlytasker.crm.dto.request.SetClientRequireLinkPasswordRequest;
import xyz.hustlytasker.crm.dto.request.SetClientBriefRequest;
import xyz.hustlytasker.crm.dto.request.SetBrandFolderRequest;
import xyz.hustlytasker.crm.dto.response.ClientBriefResponse;
import xyz.hustlytasker.crm.dto.response.ClientDetailResponse;
import xyz.hustlytasker.crm.dto.response.ClientResponse;
import xyz.hustlytasker.crm.dto.response.ClientTrashResponse;
import xyz.hustlytasker.crm.dto.response.ProjectSummaryResponse;
import xyz.hustlytasker.crm.dto.response.RestoreClientResponse;
import xyz.hustlytasker.crm.entity.Project;
import xyz.hustlytasker.crm.repository.ProjectRepository;
import xyz.hustlytasker.crm.service.ClientService;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.task.repository.TaskRepository;
import xyz.hustlytasker.task.util.TaskStatusCatalog;
import xyz.hustlytasker.tenant.access.AccessPermission;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * F15 Giai đoạn C — implementation duy nhất của {@link ClientService}. Xem javadoc interface + checklist
 * §3 cụm A cho từng bước.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClientServiceImpl implements ClientService {

    private static final String ACTIVE_STATUS = "ACTIVE";
    private static final String SOFT_DELETED_STATUS = "SOFT_DELETED";
    private static final String MERGED_STATUS = "MERGED";
    private static final String ADVISORY_LOCK_PREFIX = "crm:client-name:";
    // D9 — cùng cửa sổ 30 ngày WorkspaceServiceImpl.RESTORE_WINDOW_DAYS dùng, không có con số riêng nào
    // trong diagram F15 cho việc này.
    private static final long RESTORE_WINDOW_DAYS = 30;
    /** V57 — a sidebar with more headings than brands has stopped being a sidebar. */
    private static final long MAX_BRAND_FOLDERS = 50;

    // Drag-and-drop reorder — sortOrder trước, id (thứ tự tạo) làm tiebreak. Mọi hàng cũ mặc định
    // sortOrder=0 (V16 migration), nên với dữ liệu chưa từng kéo-thả lần nào, comparator này rơi về đúng
    // thứ tự id hiện tại — không có gì đổi cho tới khi có người thật sự dùng tính năng này.
    private static final Comparator<Client> ROOT_ORDER =
            Comparator.comparing(Client::getSortOrder).thenComparing(Client::getId);

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ClientRepository clientRepository;
    private final ClientAdminService clientAdminService;
    private final xyz.hustlytasker.client.repository.BrandFolderRepository brandFolderRepository;
    private final xyz.hustlytasker.client.service.BrandFolderAdminService brandFolderAdminService;
    private final ProjectRepository projectRepository;
    private final AuditLogService auditLogService;

    /**
     * P7 F3 / OPEN_ITEMS N11 (2026-09-03) — bean {@code Clock} của F05 A9. Dùng cho <b>cả hai nửa</b> của
     * cửa sổ khôi phục 30 ngày: {@link #deleteClient} <b>ghi</b> hạn, {@link #restoreClient} <b>đọc</b> hạn.
     *
     * <h2>P6-9 (2026-09-04) — vì sao đoạn javadoc cũ ở đây là SAI, và nó đã dẫn tới đâu</h2>
     * Bản P7 F3 chỉ chuyển nửa ĐỌC sang {@code Clock} và biện minh cho nửa còn lại bằng câu: <i>"Chúng chỉ
     * ĐÓNG DẤU thời điểm ({@code now} và {@code now.plusDays(30)} lúc soft-delete), không QUYẾT ĐỊNH gì
     * theo thời gian"</i>. Vế {@code now} ({@code deletedAt}) thì đúng. Vế {@code now.plusDays(30)} thì
     * <b>không</b>: giá trị đó là <b>đầu vào duy nhất</b> của phép quyết định ở {@link #restoreClient}, nên
     * cổng 30 ngày có một nửa nằm ngoài tầm của {@code Clock} — đúng thứ P7 F3 đi vá nửa kia.
     *
     * <p><b>Bằng chứng cái giá đã trả:</b> ba test biên của cổng này không gọi được {@code deleteClient}
     * dưới clock giả (hạn sẽ đóng dấu theo giờ THẬT còn cổng đọc giờ GIẢ, hai nửa không gặp nhau), nên
     * chúng phải {@code setHardDeleteAfter} thẳng trên entity — xem {@code ClientServiceImplTest}
     * {@code arrangeTrashedRoot}. Workaround đó chính là hình dạng của khoảng lệch này.
     *
     * <p>Trong production không có lỗi nào cho người dùng ({@code ClockConfig} là
     * {@code Clock.systemDefaultZone()}, hai nguồn trùng nhau) — đây là lỗ về <b>khả năng test</b> cộng một
     * câu javadoc sai. Vá vì P6 Giai đoạn B viết test mới quanh đúng cổng này.
     *
     * <p>⚠️ {@code updatedAt} của {@code ClientAdminServiceImpl} vẫn dùng {@code LocalDateTime.now()} trần
     * và <b>đúng là chỉ đóng dấu</b> — không code nào quyết định gì theo nó. Ranh giới N11 vẫn ở đó; chỉ
     * chỗ đặt nó là sai.
     */
    private final Clock clock;
    private final EntitlementsService entitlementsService;
    private final ProfileAccessService profileAccessService;
    // Editors (workspace MEMBER) read the tree too, limited to the projects they have tasks in.
    private final EditorClientScope editorClientScope;
    // W5 review fix: a moved client's tasks may no longer admit the old brand's contacts — end what their links opened.
    private final ClientInviteAccess clientInviteAccess;
    // Video review R3 (Q1 = C, D1, V01): the Brief is per workspace, revision-checked, and written under the EDIT_BRIEF grant.
    private final xyz.hustlytasker.crm.repository.ProjectWorkspaceBriefRepository projectBriefRepository;
    private final ProjectEditGuard projectEditGuard;
    private final xyz.hustlytasker.tenant.access.EffectiveAccessService effectiveAccessService;
    private final xyz.hustlytasker.crm.repository.WorkspaceClientMembershipRepository workspaceClients;
    private final TaskRepository taskRepository;

    @Override
    public List<ClientResponse> getClients(String callerUserId, String workspaceId) {
        return clientTree(callerUserId, workspaceId, false);
    }

    @Override
    public List<ClientResponse> getAvailableClients(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        requireProfileAdmin(callerUserId, resolveProfileId(loadActiveWorkspace(workspaceId)));
        return clientTree(callerUserId, workspaceId, true);
    }

    @Override
    @Transactional
    public ClientResponse includeClient(String callerUserId, String workspaceId, Integer clientId) {
        String profileId = requireFolderWriter(callerUserId, workspaceId);
        Client client = clientRepository.findByIdAndProfileId(clientId, profileId)
                .filter(c -> ACTIVE_STATUS.equals(c.getStatus()))
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        workspaceClients.include(workspaceId, clientId, profileId, callerUserId, "EXPLICIT_ADD");
        return visibleResponse(client, null, callerUserId, workspaceId);
    }

    private List<ClientResponse> clientTree(String callerUserId, String workspaceId, boolean available) {
        // msg#3 — "verifyFinanceAccess" trên diagram, nhưng cùng một cuộc gọi WorkspaceAccessService
        // .verifyAccess(ADMIN) mà createClient dùng qua tên "verifyWorkspaceAccess" (checklist §3 note:
        // hai tên của cùng một guard trong thư viện component dùng chung, không phải hai quyền khác nhau).
        //
        // THỨ TỰ ở đây là hợp đồng, không phải tình cờ: verifyAccess (chỉ cần workspaceId, tự tra
        // WorkspaceMember) phải chạy TRƯỚC bất kỳ lần đọc bảng Workspace nào — cùng khuôn
        // InvoiceServiceImpl (F14). Đảo ngược thứ tự (đọc Workspace rồi mới verifyAccess) sẽ để lộ
        // WORKSPACE_NOT_ACTIVE (workspace tồn tại và đã vào thùng rác) cho BẤT KỲ ai đoán đúng một
        // workspaceId, kể cả người chưa từng là thành viên — một oracle IDOR y hệt thứ WORKSPACE_ACCESS_DENIED
        // được gộp chung mã để chặn ở mọi Fxx khác.
        //
        // Editor scope (2026-10): MEMBER+ reads, and a MEMBER gets only the brands and projects their assigned tasks
        // live in — the same tree, smaller. Still verifyAccess before the Workspace row (inside requireMember).
        WorkspaceRole role = editorClientScope.requireMember(callerUserId, workspaceId);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        java.util.Optional<Set<Integer>> scope =
                editorClientScope.navigationClientIds(callerUserId, workspaceId, role, profileId);
        Set<Integer> present = available ? null : workspaceClients.visibleClientIds(workspaceId, profileId);
        java.util.function.Predicate<Client> inScope = c -> (present == null || present.contains(c.getId()))
                && scope.map(ids -> ids.contains(c.getId())).orElse(true);

        var money = effectiveAccessService.effective(callerUserId, workspaceId);
        List<Client> roots = clientRepository.findByProfileIdAndParentIdIsNullAndStatus(profileId, ACTIVE_STATUS)
                .stream().filter(inScope).toList();

        // Two queries, not 1 + one-per-root. The per-root read is still there for the single-client paths
        // below (a rename answers about one brand), but a whole list asking N times over is the N+1 the
        // dashboard paid on every page.
        Map<Integer, List<ClientResponse>> childrenByParent = clientRepository
                .findByProfileIdAndParentIdIsNotNullAndStatus(profileId, ACTIVE_STATUS)
                .stream()
                .filter(inScope)
                .sorted(ROOT_ORDER)
                .collect(Collectors.groupingBy(
                        Client::getParentId,
                        LinkedHashMap::new,
                        Collectors.mapping(c -> toResponse(c, null, money.covers(xyz.hustlytasker.tenant.access.AccessPermission.VIEW_MONEY, c.getId())), Collectors.toList())));

        List<ClientResponse> responses = roots.stream()
                .sorted(ROOT_ORDER)
                .map(root -> toResponse(root, childrenByParent.getOrDefault(root.getId(), List.of()), money.covers(xyz.hustlytasker.tenant.access.AccessPermission.VIEW_MONEY, root.getId())))
                .toList();

        // Other CRM responses stay unset. No money permission on any returned row means no aggregate query.
        if (!available && responses.stream()
                .flatMap(root -> Stream.concat(Stream.of(root), root.getSubsidiaries().stream()))
                .anyMatch(client -> money.covers(AccessPermission.VIEW_MONEY, client.getId()))) {
            Map<Integer, TaskRepository.ClientRevenue> revenueByClient = taskRepository
                    .aggregateClientRevenueByWorkspaceId(workspaceId, TaskStatusCatalog.COMPLETED, TaskStatusCatalog.CANCELLED_ANY)
                    .stream().collect(Collectors.toMap(TaskRepository.ClientRevenue::getClientId, r -> r));
            for (ClientResponse root : responses) {
                BigDecimal completed = BigDecimal.ZERO;
                BigDecimal open = BigDecimal.ZERO;
                for (ClientResponse client : Stream.concat(Stream.of(root), root.getSubsidiaries().stream()).toList()) {
                    if (!money.covers(AccessPermission.VIEW_MONEY, client.getId())) continue;
                    var revenue = revenueByClient.get(client.getId());
                    client.setRevenueUSD(revenue == null ? BigDecimal.ZERO : revenue.getRevenueUSD());
                    client.setOpenRevenueUSD(revenue == null ? BigDecimal.ZERO : revenue.getOpenRevenueUSD());
                    completed = completed.add(client.getRevenueUSD());
                    open = open.add(client.getOpenRevenueUSD());
                }
                // A child's grant never reveals its parent's money. Hidden children never contribute to the parent.
                if (money.covers(AccessPermission.VIEW_MONEY, root.getId())) {
                    root.setRevenueUSD(completed);
                    root.setOpenRevenueUSD(open);
                }
            }
        }
        return responses;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public ClientResponse createClient(String callerUserId, String workspaceId, CreateClientRequest request) {
        // msg#11 — "verifyWorkspaceAccess(workspaceId, ADMIN)", trực tiếp (không qua tên "Finance" như
        // getClients — cùng một guard, xem note ở trên). Thứ tự: verifyAccess TRƯỚC loadActiveWorkspace,
        // cùng lý do IDOR đã ghi ở getClients.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        // F17 E: khoá ghi theo gói.
        entitlementsService.assertWriteAllowed(profileId);

        String normalizedName = normalize(request.getName());
        Integer parentId = request.getParentId();

        // msg#14 (D5) — khoá TRƯỚC khi đọc/kiểm bất kỳ điều kiện nào, giữ tới hết transaction này.
        projectRepository.acquireAdvisoryLock(
                ADVISORY_LOCK_PREFIX + profileId + ":" + normalizedName + ":" + parentId);

        // msg#15 nhánh 1 — parent (nếu có) phải còn ACTIVE, không được nằm trong Thùng rác/đã gộp.
        if (parentId != null) {
            clientRepository.findByIdAndProfileId(parentId, profileId)
                    .filter(p -> ACTIVE_STATUS.equals(p.getStatus()))
                    .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_PARENT_NOT_ACTIVE));
        }

        // msg#15 nhánh 2 — chống trùng tên NFC-normalize + lowercase, cùng cấp (cùng parentId) trong
        // cùng profile. excludeId luôn null ở createClient (chưa có id để loại trừ) — restoreClient (D3,
        // chưa build) sẽ là caller thứ hai của cùng phép so sánh, có excludeId thật.
        if (isDuplicateName(profileId, normalizedName, parentId, Set.of())) {
            throw new AppException(ErrorCode.CRM_CLIENT_DUPLICATE_NAME);
        }

        // msg#18-19 — INSERT thật giao cho client::service (D1, client sở hữu bảng).
        // VX-NAV-TIMELINE: the range is checked BEFORE the client exists, so a bad pair can't leave a project
        // behind with no dates and an error on screen.
        requireValidTimeline(request.getStartDate(), request.getEndDate());
        // Video review R1 (V07): "New brand" from a folder's menu files the brand there in this transaction — checked BEFORE
        // the INSERT (another agency's or a made-up folder is 1412 and no brand is left behind). A campaign ignores it.
        String brandFolderId = parentId != null || request.getBrandFolderId() == null || request.getBrandFolderId().isBlank()
                ? null : request.getBrandFolderId().trim();
        if (brandFolderId != null && brandFolderRepository.findByIdAndProfileId(brandFolderId, profileId).isEmpty()) {
            throw new AppException(ErrorCode.BRAND_FOLDER_NOT_FOUND);
        }

        Client created = clientAdminService.createClient(request.getName(), parentId, profileId);
        workspaceClients.include(workspaceId, created.getId(), profileId, callerUserId, "USER_CREATED");
        if (request.getStartDate() != null) {
            clientAdminService.setTimeline(created.getId(), request.getStartDate(), request.getEndDate());
            created.setStartDate(request.getStartDate());
            created.setEndDate(request.getEndDate());
        }
        // VX-E01: an internal brand is the agency's own. Only a brand has a kind — a campaign follows its brand.
        if (parentId == null && request.getBrandKind() == xyz.hustlytasker.client.entity.BrandKind.INTERNAL) {
            clientAdminService.setBrandKind(created.getId(), xyz.hustlytasker.client.entity.BrandKind.INTERNAL);
            created.setBrandKind(xyz.hustlytasker.client.entity.BrandKind.INTERNAL);
        }
        if (brandFolderId != null) {
            clientAdminService.setBrandFolder(created.getId(), brandFolderId);
            created.setBrandFolderId(brandFolderId);
        }
        return visibleResponse(created, null, callerUserId, workspaceId);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public ClientResponse setClientTimeline(String callerUserId, String workspaceId, Integer clientId,
                                            xyz.hustlytasker.crm.dto.request.SetClientTimelineRequest request) {
        // Same IDOR order, profile-admin rule and plan write lock as setClientGroup.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        entitlementsService.assertWriteAllowed(profileId);

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(target.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }
        // Unlike a group, a period belongs to a campaign as much as to a brand — no root-only rule here.
        requireValidTimeline(request.getStartDate(), request.getEndDate());

        clientAdminService.setTimeline(clientId, request.getStartDate(), request.getEndDate());
        target.setStartDate(request.getStartDate());
        target.setEndDate(request.getEndDate());

        try {
            auditLogService.record(workspaceId, profileId, callerUserId, "crm.client_timeline_changed",
                    "Client", String.valueOf(clientId));
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=timeline_changed clientId={}", clientId, e);
        }
        return visibleResponse(target, null, callerUserId, workspaceId);
    }

    /** V60 — the Project Level View's stages; null clears the hand-set stage. */
    private static final java.util.Set<String> PROJECT_STAGES =
            java.util.Set.of("IN_PROGRESS", "IN_REVISIONS", "CLIENT_APPROVAL", "DONE", "ARCHIVED");

    @Override
    @Transactional
    public ClientResponse setClientStage(String callerUserId, String workspaceId, Integer clientId,
                                         xyz.hustlytasker.crm.dto.request.SetClientStageRequest request) {
        // Same IDOR order, profile-admin rule and plan write lock as setClientTimeline.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        entitlementsService.assertWriteAllowed(profileId);

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(target.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }
        String stage = request == null ? null : request.getStage();
        if (stage != null && !PROJECT_STAGES.contains(stage)) {
            throw new AppException(ErrorCode.CRM_CLIENT_STAGE_INVALID);
        }

        clientAdminService.setProjectStage(clientId, stage);
        target.setProjectStage(stage);

        try {
            auditLogService.record(workspaceId, profileId, callerUserId, "crm.client_stage_changed",
                    "Client", String.valueOf(clientId));
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=stage_changed clientId={}", clientId, e);
        }
        return visibleResponse(target, null, callerUserId, workspaceId);
    }

    // ── Brand folders (V57) ────────────────────────────────────────────────────────────────────────────────
    //
    // Read is the client list's gate (workspace ADMIN); writing a folder is the same profile-admin + plan-lock rule
    // as filing a brand into one, because a heading nobody asked for is as disruptive to the sidebar as a move.

    @Override
    @Transactional(readOnly = true)
    public java.util.List<xyz.hustlytasker.crm.dto.response.BrandFolderResponse> getBrandFolders(
            String callerUserId, String workspaceId) {
        // Editor scope: a MEMBER sees only the folders that hold one of the brands in their tree.
        WorkspaceRole role = editorClientScope.requireMember(callerUserId, workspaceId);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        java.util.Optional<Set<Integer>> scope =
                editorClientScope.navigationClientIds(callerUserId, workspaceId, role, profileId);
        Set<String> scopedFolderIds = scope.map(ids -> clientRepository.findAllById(ids).stream()
                        .map(Client::getBrandFolderId)
                        .filter(java.util.Objects::nonNull)
                        .collect(Collectors.toSet()))
                .orElse(null);
        return brandFolderRepository.findByProfileIdOrderByPositionAscCreatedAtAsc(profileId).stream()
                .filter(folder -> scopedFolderIds == null || scopedFolderIds.contains(folder.getId()))
                .map(xyz.hustlytasker.crm.dto.response.BrandFolderResponse::fromEntity)
                .toList();
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public xyz.hustlytasker.crm.dto.response.BrandFolderResponse createBrandFolder(
            String callerUserId, String workspaceId, xyz.hustlytasker.crm.dto.request.BrandFolderRequest request) {
        String profileId = requireFolderWriter(callerUserId, workspaceId);
        String name = requireFolderName(profileId, request.getName(), null);
        if (brandFolderRepository.countByProfileId(profileId) >= MAX_BRAND_FOLDERS) {
            throw new AppException(ErrorCode.BRAND_FOLDER_LIMIT);
        }
        var created = brandFolderAdminService.create(profileId, name, callerUserId);
        audit(workspaceId, profileId, callerUserId, "crm.brand_folder_created", created.getId());
        return xyz.hustlytasker.crm.dto.response.BrandFolderResponse.fromEntity(created);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public xyz.hustlytasker.crm.dto.response.BrandFolderResponse renameBrandFolder(
            String callerUserId, String workspaceId, String folderId,
            xyz.hustlytasker.crm.dto.request.BrandFolderRequest request) {
        String profileId = requireFolderWriter(callerUserId, workspaceId);
        var folder = brandFolderRepository.findByIdAndProfileId(folderId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.BRAND_FOLDER_NOT_FOUND));
        String name = requireFolderName(profileId, request.getName(), folder.getName());
        brandFolderAdminService.rename(folderId, name);
        folder.setName(name);
        audit(workspaceId, profileId, callerUserId, "crm.brand_folder_renamed", folderId);
        return xyz.hustlytasker.crm.dto.response.BrandFolderResponse.fromEntity(folder);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void deleteBrandFolder(String callerUserId, String workspaceId, String folderId) {
        String profileId = requireFolderWriter(callerUserId, workspaceId);
        brandFolderRepository.findByIdAndProfileId(folderId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.BRAND_FOLDER_NOT_FOUND));
        // The brands inside are NOT deleted: the column is ON DELETE SET NULL, so they go back to the top level.
        brandFolderAdminService.delete(folderId);
        audit(workspaceId, profileId, callerUserId, "crm.brand_folder_deleted", folderId);
    }

    /** The write rule shared by all three: workspace ADMIN, profile ADMIN, and the plan not locked. */
    private String requireFolderWriter(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        entitlementsService.assertWriteAllowed(profileId);
        return profileId;
    }

    /** Trimmed, non-empty and not another folder's name here. Renaming to its own name is allowed (a no-op). */
    private String requireFolderName(String profileId, String raw, String currentName) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            throw new AppException(ErrorCode.BRAND_FOLDER_NAME_REQUIRED);
        }
        boolean unchanged = currentName != null && currentName.equalsIgnoreCase(name);
        if (!unchanged && brandFolderRepository.existsByProfileIdAndNameIgnoreCase(profileId, name)) {
            throw new AppException(ErrorCode.BRAND_FOLDER_NAME_TAKEN);
        }
        return name;
    }

    private void audit(String workspaceId, String profileId, String callerUserId, String action, String targetId) {
        try {
            auditLogService.record(workspaceId, profileId, callerUserId, action, "BrandFolder", targetId);
        } catch (RuntimeException e) {
            log.warn("crm.brand_folder.audit_write_failed action={} id={}", action, targetId, e);
        }
    }

    /** Both set with end on or after start, or both empty. One date alone is not a period. */
    private void requireValidTimeline(java.time.LocalDate start, java.time.LocalDate end) {
        if (start == null && end == null) {
            return;
        }
        if (start == null || end == null || end.isBefore(start)) {
            throw new AppException(ErrorCode.CRM_CLIENT_TIMELINE_INVALID);
        }
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void deleteClient(String callerUserId, String workspaceId, Integer clientId) {
        // D8 — cùng thứ tự IDOR đã lập cho getClients/createClient.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));

        // Idempotent — cùng khuôn WorkspaceServiceImpl.deleteWorkspace: xoá lại một client đã trong thùng
        // rác không làm gì thêm, không reset lại cửa sổ khôi phục.
        if (SOFT_DELETED_STATUS.equals(target.getStatus())) {
            return;
        }

        // D8 — walk toàn bộ subtree ACTIVE bằng BFS, dùng lại method đọc đã có sẵn (không method mới).
        List<Integer> subtreeIds = collectSubtree(profileId, target, ACTIVE_STATUS).stream()
                .map(Client::getId)
                .toList();

        // P6-9 (B0, 2026-09-04) — `now(clock)`, KHÔNG `now()` trần: `now.plusDays(30)` bên dưới là hạn mà
        // restoreClient đọc để quyết định, nên hai nửa của cùng một cổng phải đọc cùng một đồng hồ. Xem
        // javadoc field `clock`.
        LocalDateTime now = LocalDateTime.now(clock);
        clientAdminService.softDeleteSubtree(subtreeIds, now, now.plusDays(RESTORE_WINDOW_DAYS));

        // P7 F1 — best-effort: audit hỏng KHÔNG được kéo theo rollback nghiệp vụ. Khối try/catch này chỉ
        // có tác dụng vì record() là REQUIRES_NEW (P7-15) — trước đó INSERT chạy lúc flush, sau khi catch
        // đã đóng. Bỏ REQUIRES_NEW đi thì dòng này lặng lẽ mất tác dụng mà không test nào đỏ.
        try {
            auditLogService.record(workspaceId, profileId, callerUserId, "crm.client_soft_deleted", "Client",
            String.valueOf(clientId));
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=soft_deleted", e);
        }
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public RestoreClientResponse restoreClient(String callerUserId, String workspaceId, Integer clientId) {
        // D9 — cùng thứ tự IDOR.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        // F17 F: khôi phục là đường GHI — khoá theo gói (ô "restore client" của bảng rule × path).
        entitlementsService.assertWriteAllowed(profileId);

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));

        if (!SOFT_DELETED_STATUS.equals(target.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_SOFT_DELETED);
        }
        // P7 F3 — cổng thời gian THẬT: câu này quyết định một client trong thùng rác còn khôi phục
        // được hay không. Trước lượt này nó dùng LocalDateTime.now() trần, nên biên 30 ngày không
        // test được mà không Thread.sleep — và vì thế chưa từng có test nào. Xem N11 / P7-10.
        if (target.getHardDeleteAfter() != null
                && target.getHardDeleteAfter().isBefore(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.CRM_CLIENT_RESTORE_WINDOW_EXPIRED);
        }

        // ── P6 Giai đoạn B (Q-P6-2 = subtree) ──────────────────────────────────────────────────────
        // msg#5 `collectClientSubtreeIds(id, SOFT_DELETED)` + msg#8 `updateMany`. Đối xứng với
        // deleteClient: xoá kéo cả cây xuống thì khôi phục kéo cả cây lên.
        List<Client> subtree = collectSubtree(profileId, target, SOFT_DELETED_STATUS);
        List<Integer> subtreeIds = subtree.stream().map(Client::getId).toList();
        Set<Integer> restoringIds = Set.copyOf(subtreeIds);

        // B2a — khoá advisory cho MỌI cặp (tên, parentId) sắp thành ACTIVE, không chỉ của node gốc.
        //
        // Vì sao không thể làm hẹp hơn: bảng `Client` **KHÔNG có unique index nào trên tên** (kiểm
        // V1__baseline.sql 2026-09-04 — chỉ có `Client_profileId_status_idx` và
        // `Client_status_deletedAt_idx`, cả hai non-unique). Tức khoá advisory này là lớp bảo vệ DUY NHẤT
        // chống trùng tên; không có lưới đỡ nào ở tầng DB để "cứ thử rồi bắt exception" như D10 làm với
        // Invoice. Khoá mỗi node gốc rồi để phần còn lại cho DB là một phương án KHÔNG tồn tại ở đây.
        //
        // `distinct().sorted()` không phải để cho đẹp: hai lượt restore chạy song song trên hai cây giao
        // nhau mà lấy khoá theo thứ tự khác nhau là một deadlock kinh điển. Thứ tự tổng cố định ⇒ không.
        subtree.stream()
                .map(c -> ADVISORY_LOCK_PREFIX + profileId + ":" + normalize(c.getName()) + ":" + c.getParentId())
                .distinct()
                .sorted()
                .forEach(projectRepository::acquireAdvisoryLock);

        // B3 — CHỈ parent của node GỐC phải còn ACTIVE. Parent của mọi node còn lại nằm bên trong chính
        // subtree đang khôi phục, nên kiểm chúng sẽ luôn thất bại (lúc kiểm chúng vẫn đang SOFT_DELETED)
        // và biến một thao tác hợp lệ thành CRM_CLIENT_PARENT_NOT_ACTIVE giả.
        if (target.getParentId() != null) {
            clientRepository.findByIdAndProfileId(target.getParentId(), profileId)
                    .filter(p -> ACTIVE_STATUS.equals(p.getStatus()))
                    .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_PARENT_NOT_ACTIVE));
        }

        // ── B2 + B2c — guard trùng tên chạy cho TỪNG node, và hậu duệ va chạm thì BỎ QUA chứ không
        //    chặn cả lượt (P6-11, chủ dự án chốt 2026-09-04). Hai phép kiểm khác nhau:
        //
        //    (1) đụng một client ACTIVE đang sống ở cùng cấp;
        //    (2) đụng một node KHÁC cũng đang trong thùng rác, cùng cấp — trạng thái này tạo được bằng
        //        endpoint công khai (guard của createClient chỉ soi sibling ACTIVE, nên "tạo Acme → xoá →
        //        tạo Acme → xoá" hợp lệ ở từng bước), và phép kiểm (1) KHÔNG bắt được vì không hàng ACTIVE
        //        nào tồn tại để so.
        //
        //    ⚠️ Node GỐC va chạm thì vẫn NÉM — hành vi đã ship từ F15 D9 cho một ca vốn đã đúng. Phép bỏ
        //    qua chỉ áp cho hậu duệ. Xem javadoc RestoreClientResponse.

        // Đếm trước: một khoá (parentId, tên) xuất hiện >1 lần trong subtree nghĩa là CẢ HAI node mang khoá
        // đó cùng va chạm. Phải biết điều này trước khi duyệt, vì node thứ nhất không thể tự biết mình có
        // trùng với một node đứng sau hay không.
        Map<String, Long> countBySiblingKey = subtree.stream()
                .collect(Collectors.groupingBy(c -> c.getParentId() + "/" + normalize(c.getName()),
                        Collectors.counting()));

        List<RestoreClientResponse.SkippedClient> skipped = new ArrayList<>();
        Set<Integer> skippedIds = new HashSet<>();
        List<Integer> toRestore = new ArrayList<>();

        // `subtree` là BFS nên cha luôn được duyệt TRƯỚC con — đó là thứ làm cho phép lan PARENT_SKIPPED ở
        // ngay dưới chỉ cần một lượt duyệt, không phải một vòng lặp tới điểm bất động.
        for (Client c : subtree) {
            String name = normalize(c.getName());

            if (skippedIds.contains(c.getParentId())) {
                // Luật 2: bỏ một node thì bỏ cả cây con. Khôi phục một node mà cha nó ở lại thùng rác tạo
                // ra đúng trạng thái CRM_CLIENT_PARENT_NOT_ACTIVE sinh ra để ngăn.
                skippedIds.add(c.getId());
                skipped.add(new RestoreClientResponse.SkippedClient(c.getId(), c.getName(),
                        RestoreClientResponse.SkipReason.PARENT_SKIPPED));
                continue;
            }

            RestoreClientResponse.SkipReason reason = null;
            // `restoringIds` bị loại ra cho chắc — thực tế chúng đang SOFT_DELETED nên không lọt vào kết
            // quả ACTIVE, nhưng phép loại này giữ cho câu lệnh đúng nếu sau này ai nới isDuplicateName.
            if (isDuplicateName(profileId, name, c.getParentId(), restoringIds)) {
                reason = RestoreClientResponse.SkipReason.DUPLICATE_NAME_WITH_ACTIVE;
            } else if (countBySiblingKey.get(c.getParentId() + "/" + name) > 1) {
                // Luật 1: không chọn hộ ai thắng — CẢ HAI node mang khoá này đều bị bỏ.
                reason = RestoreClientResponse.SkipReason.DUPLICATE_NAME_WITHIN_TRASH;
            }

            if (reason == null) {
                toRestore.add(c.getId());
            } else if (c == target) {
                throw new AppException(ErrorCode.CRM_CLIENT_DUPLICATE_NAME);
            } else {
                skippedIds.add(c.getId());
                skipped.add(new RestoreClientResponse.SkippedClient(c.getId(), c.getName(), reason));
            }
        }

        clientAdminService.restoreSubtree(toRestore);

        // P7 F1 — best-effort: audit hỏng KHÔNG được kéo theo rollback nghiệp vụ. Khối try/catch này chỉ
        // có tác dụng vì record() là REQUIRES_NEW (P7-15) — trước đó INSERT chạy lúc flush, sau khi catch
        // đã đóng. Bỏ REQUIRES_NEW đi thì dòng này lặng lẽ mất tác dụng mà không test nào đỏ.
        try {
            auditLogService.record(workspaceId, profileId, callerUserId, "crm.client_restored", "Client",
            String.valueOf(clientId));
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=restored", e);
        }

        // B2c — một lượt khôi phục bỏ sót hàng nào thì phải để lại vết CÓ THỂ TRUY được, không chỉ trả về
        // cho người đang bấm nút. Dòng audit ở trên gắn với `clientId` gốc và không có cột nào chứa danh
        // sách này (AuditLog.beforeData/afterData chưa được điền — xem P7-3), nên SLF4J là chỗ duy nhất.
        if (!skipped.isEmpty()) {
            log.warn("crm.client.restore_partial rootId={} restored={} skipped={}",
                    clientId, toRestore.size(), skipped);
        }

        return new RestoreClientResponse(List.copyOf(toRestore), List.copyOf(skipped));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void permanentlyDeleteClient(String callerUserId, String workspaceId, Integer clientId) {
        // D10 — cùng thứ tự IDOR.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));

        if (!SOFT_DELETED_STATUS.equals(target.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_SOFT_DELETED);
        }
        // D6 — chặn nếu còn con status khác MERGED (con ACTIVE hoặc SOFT_DELETED đều tính).
        if (clientRepository.existsByParentIdAndStatusNot(clientId, MERGED_STATUS)) {
            throw new AppException(ErrorCode.CRM_CLIENT_HAS_ACTIVE_CHILDREN);
        }

        // D10 — KHÔNG pre-check Invoice (tránh mở cạnh module crm -> finance mới). Để DB's own
        // Invoice_clientId_fkey RESTRICT tự chặn, bắt exception thật và dịch sang lỗi thân thiện.
        try {
            clientAdminService.hardDeleteClient(clientId);
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.CRM_CLIENT_HAS_INVOICE);
        }

        // P7 F1 — KHÔNG bọc: đây là action KHÔNG hoàn tác được (chủ dự án chốt 2026-09-03, xem
        // HISTORY_CODE_REVIEWS §13.16 P7-15). Không như soft-delete/restore, permanently_deleted không có
        // đường quay lại — nếu audit ghi hỏng, nghiệp vụ phải rollback theo (bare call, không try/catch),
        // khác 10 chỗ khác của P7 F1 vốn best-effort.
        auditLogService.record(workspaceId, profileId, callerUserId, "crm.client_permanently_deleted", "Client",
                String.valueOf(clientId));
    }

    @Override
    public List<ClientTrashResponse> getTrashedClients(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));

        return clientRepository.findByProfileIdAndStatusOrderByDeletedAtDesc(profileId, SOFT_DELETED_STATUS)
                .stream()
                .map(c -> ClientTrashResponse.builder()
                        .id(c.getId())
                        .name(c.getName())
                        .parentId(c.getParentId())
                        .status(c.getStatus())
                        .deletedAt(c.getDeletedAt())
                        .hardDeleteAfter(c.getHardDeleteAfter())
                        .build())
                .toList();
    }

    @Override
    public ClientDetailResponse getClientDetail(String callerUserId, String workspaceId, Integer clientId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));

        // D11 — hoạt động với MỌI status, khác getClients (chỉ ACTIVE) — một detail view vẫn cần xem được
        // client đang nằm trong thùng rác hoặc đã gộp.
        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));

        List<ClientResponse> subsidiaries = clientRepository
                .findByProfileIdAndParentIdAndStatus(profileId, clientId, ACTIVE_STATUS)
                .stream()
                .map(c -> visibleResponse(c, null, callerUserId, workspaceId))
                .toList();

        List<ProjectSummaryResponse> projects = projectRepository.findByClientId(clientId).stream()
                .map(ClientServiceImpl::toProjectSummary)
                .toList();

        return ClientDetailResponse.builder()
                .id(target.getId())
                .name(target.getName())
                .parentId(target.getParentId())
                .status(target.getStatus())
                .tier(target.getTier() == null ? null : target.getTier().name())
                .inputQuality(target.getInputQuality())
                .paymentRating(target.getPaymentRating())
                .depositBalance(canSeeClientMoney(callerUserId, workspaceId, clientId) ? target.getDepositBalance() : null)
                .deletedAt(target.getDeletedAt())
                .hardDeleteAfter(target.getHardDeleteAfter())
                .mergedIntoId(target.getMergedIntoId())
                .subsidiaries(subsidiaries)
                .projects(projects)
                .build();
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public ClientResponse moveClient(String callerUserId, String workspaceId, Integer clientId,
                                      MoveClientRequest request) {
        // Cùng thứ tự IDOR đã lập cho mọi method khác của module này.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        // F17 F: khoá ghi theo gói (ô "move client").
        entitlementsService.assertWriteAllowed(profileId);

        Integer newParentId = request.getParentId();

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(target.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }
        if (newParentId != null && newParentId.equals(clientId)) {
            throw new AppException(ErrorCode.CRM_CLIENT_INVALID_MOVE_TARGET);
        }

        // D5 shape — khoá TRƯỚC khi đọc/kiểm điều kiện nào của đích, giữ tới hết transaction. Khác
        // createClient (tên đến từ request body): ở đây không có tên mới, nên tên HIỆN TẠI của client
        // đang di chuyển đóng vai trò đó trong khoá. `newParentId` null (thăng cấp lên gốc) vẫn tạo một
        // khoá hợp lệ — String concat với null cho ra chuỗi "null", vẫn là một khoá xác định.
        String normalizedName = normalize(target.getName());
        projectRepository.acquireAdvisoryLock(
                ADVISORY_LOCK_PREFIX + profileId + ":" + normalizedName + ":" + newParentId);

        // `newParentId == null` — "biến thành client gốc" (thăng cấp), không có đích nào để kiểm: không
        // parent nào cần còn ACTIVE, và một client gốc không thể tự tạo cháu cho chính nó nên bất biến
        // cây-1-cấp không bị đe doạ theo hướng này.
        if (newParentId != null) {
            Client newParent = clientRepository.findByIdAndProfileId(newParentId, profileId)
                    .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
            if (!ACTIVE_STATUS.equals(newParent.getStatus())) {
                throw new AppException(ErrorCode.CRM_CLIENT_PARENT_NOT_ACTIVE);
            }
            // Đích phải là client GỐC — thả vào dưới một sub-client sẽ tạo ra cháu, sâu hơn một cấp mà
            // getClients/findPortalScope giả định ở khắp nơi khác.
            if (newParent.getParentId() != null) {
                throw new AppException(ErrorCode.CRM_CLIENT_INVALID_MOVE_TARGET);
            }
            // Client đang di chuyển phải là lá — di chuyển một client còn con sẽ kéo cả cháu theo, phá
            // cùng bất biến đó theo chiều ngược lại. Dùng lại đúng guard D6 của permanentlyDeleteClient.
            if (clientRepository.existsByParentIdAndStatusNot(clientId, MERGED_STATUS)) {
                throw new AppException(ErrorCode.CRM_CLIENT_INVALID_MOVE_TARGET);
            }
        }

        // D5 — chống trùng tên cùng cấp tại ĐÍCH (kể cả đích là "cấp gốc", parentId null), loại chính
        // client đang di chuyển ra khỏi phép so (nó hiện đang đứng ở cấp CŨ nên không thể tự đụng chính
        // mình, nhưng excludeIds giữ code đúng nếu parentId cũ === parentId mới, tức "kéo thả vào đúng
        // chỗ cũ" hoặc "thăng cấp một client đã sẵn là gốc").
        if (isDuplicateName(profileId, normalizedName, newParentId, Set.of(clientId))) {
            throw new AppException(ErrorCode.CRM_CLIENT_DUPLICATE_NAME);
        }

        clientAdminService.moveClient(clientId, newParentId);
        // Its tasks now belong to another brand: open() and the client messages already stop admitting the old brand's
        // contacts there (TaskBrandScope); the sessions and unlocks their personal links opened end as well.
        clientInviteAccess.endWhereNoLongerEligibleOnTasksOf(profileId, clientId);

        try {
            auditLogService.record(workspaceId, profileId, callerUserId, "crm.client_moved", "Client",
                    String.valueOf(clientId));
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=moved", e);
        }

        Client moved = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        return visibleResponse(moved, null, callerUserId, workspaceId);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public List<ClientResponse> reorderClients(String callerUserId, String workspaceId, List<Integer> orderedIds) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        // F17 F: khoá ghi theo gói (ô "reorder client").
        entitlementsService.assertWriteAllowed(profileId);

        List<Client> roots = clientRepository.findByProfileIdAndParentIdIsNullAndStatus(profileId, ACTIVE_STATUS);

        // orderedIds phải khớp CHÍNH XÁC tập id gốc hiện tại — không thiếu (một client mất sortOrder,
        // rơi tự do lần đọc sau), không thừa (một id lạ/đã xoá lặng lẽ bị bỏ qua). LinkedHashSet giữ thứ
        // tự để so sánh kích cỡ đơn giản hoá thành so sánh tập hợp.
        Set<Integer> currentRootIds = roots.stream().map(Client::getId).collect(Collectors.toSet());
        Set<Integer> requestedIds = new LinkedHashSet<>(orderedIds);
        if (requestedIds.size() != orderedIds.size() || !requestedIds.equals(currentRootIds)) {
            throw new AppException(ErrorCode.CRM_CLIENT_REORDER_MISMATCH);
        }

        Map<Integer, Integer> sortOrderByClientId = new HashMap<>();
        for (int i = 0; i < orderedIds.size(); i++) {
            sortOrderByClientId.put(orderedIds.get(i), i);
        }
        clientAdminService.updateSortOrders(sortOrderByClientId);

        try {
            auditLogService.record(workspaceId, profileId, callerUserId, "crm.clients_reordered", "Client", null);
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=reordered", e);
        }

        return getClients(callerUserId, workspaceId);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public ClientResponse swapWithParent(String callerUserId, String workspaceId, Integer clientId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        // F17 F: khoá ghi theo gói (ô "swap with parent").
        entitlementsService.assertWriteAllowed(profileId);

        Client child = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(child.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }
        Integer parentId = child.getParentId();
        // Đã là gốc — không có gì để đổi chỗ cùng.
        if (parentId == null) {
            throw new AppException(ErrorCode.CRM_CLIENT_INVALID_MOVE_TARGET);
        }
        Client parent = clientRepository.findByIdAndProfileId(parentId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(parent.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_PARENT_NOT_ACTIVE);
        }

        // `child` phải là con DUY NHẤT của `parent` — nếu không, những anh em còn lại của nó sẽ thành
        // cháu của `child` ngay khi `parent` chuyển xuống làm con, sâu hơn một cấp mà getClients/
        // findPortalScope giả định ở khắp nơi khác. Cùng bất biến depth-1 mà moveClient đã lập.
        List<Client> siblings = clientRepository
                .findByProfileIdAndParentIdAndStatus(profileId, parentId, ACTIVE_STATUS);
        boolean isOnlyChild = siblings.size() == 1 && siblings.get(0).getId().equals(clientId);
        if (!isOnlyChild) {
            throw new AppException(ErrorCode.CRM_CLIENT_INVALID_MOVE_TARGET);
        }

        // D5 shape — khoá cả hai khoá TRƯỚC khi kiểm trùng tên, theo thứ tự cố định (sorted) để tránh
        // deadlock với một lượt swap/move/create khác đang khoá chồng lấn.
        String childKey = ADVISORY_LOCK_PREFIX + profileId + ":" + normalize(child.getName()) + ":null";
        String parentKey = ADVISORY_LOCK_PREFIX + profileId + ":" + normalize(parent.getName()) + ":" + clientId;
        Stream.of(childKey, parentKey).sorted().forEach(projectRepository::acquireAdvisoryLock);

        // child lên gốc: không được trùng tên với một root ACTIVE khác. parent xuống làm con của child:
        // không được trùng tên với một sibling khác dưới child — luôn qua (child vừa được chứng minh
        // isOnlyChild, tức CHƯA có con nào của riêng nó), giữ lại cho đúng khuôn defensive chung.
        if (isDuplicateName(profileId, normalize(child.getName()), null, Set.of(clientId))) {
            throw new AppException(ErrorCode.CRM_CLIENT_DUPLICATE_NAME);
        }
        if (isDuplicateName(profileId, normalize(parent.getName()), clientId, Set.of(parentId))) {
            throw new AppException(ErrorCode.CRM_CLIENT_DUPLICATE_NAME);
        }

        // The promoted child takes the parent's place in the tree, including its sidebar folder (V29/V57). Read it
        // BEFORE the moves: moveClient clears it on the parent, and `parent` is that same managed entity.
        String parentFolderId = parent.getBrandFolderId();
        clientAdminService.moveClient(clientId, null);
        clientAdminService.moveClient(parentId, clientId);
        if (parentFolderId != null) {
            clientAdminService.setBrandFolder(clientId, parentFolderId);
        }

        try {
            auditLogService.record(workspaceId, profileId, callerUserId, "crm.clients_swapped", "Client",
                    String.valueOf(clientId));
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=swapped", e);
        }

        Client promoted = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        return toResponseWithSubsidiaries(promoted, callerUserId, workspaceId);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public ClientResponse renameClient(String callerUserId, String workspaceId, Integer clientId,
                                        RenameClientRequest request) {
        // Cùng thứ tự IDOR đã lập cho mọi method khác của module này.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        // F17 F: khoá ghi theo gói (ô "rename client").
        entitlementsService.assertWriteAllowed(profileId);

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(target.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }

        String newName = request.getName().trim();
        String normalizedName = normalize(newName);

        // D5 shape — khoá TRƯỚC khi kiểm trùng tên, giữ tới hết transaction. parentId không đổi ở đây
        // (khác createClient/moveClient, nơi khoá gắn với cấp ĐÍCH) — khoá theo cấp HIỆN TẠI của client.
        projectRepository.acquireAdvisoryLock(
                ADVISORY_LOCK_PREFIX + profileId + ":" + normalizedName + ":" + target.getParentId());

        // Chống trùng tên cùng cấp, loại chính client đang đổi tên ra khỏi phép so (đổi tên thành đúng
        // tên hiện tại của chính nó — vd double-click rồi Enter không sửa gì — vẫn phải qua được).
        if (isDuplicateName(profileId, normalizedName, target.getParentId(), Set.of(clientId))) {
            throw new AppException(ErrorCode.CRM_CLIENT_DUPLICATE_NAME);
        }

        clientAdminService.renameClient(clientId, newName);

        try {
            auditLogService.record(workspaceId, profileId, callerUserId, "crm.client_renamed", "Client",
                    String.valueOf(clientId));
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=renamed", e);
        }

        Client renamed = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        return visibleResponse(renamed, null, callerUserId, workspaceId);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public ClientResponse setRequireLinkPassword(String callerUserId, String workspaceId, Integer clientId,
                                                 SetClientRequireLinkPasswordRequest request) {
        // Same IDOR order, profile-admin rule and plan write lock as setAcceptsRequests.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        entitlementsService.assertWriteAllowed(profileId);

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(target.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }

        boolean required = request.getRequireLinkPassword();
        clientAdminService.setRequireLinkPassword(clientId, required);

        try {
            auditLogService.record(workspaceId, profileId, callerUserId,
                    required ? "crm.client_link_password_required" : "crm.client_link_password_optional",
                    "Client", String.valueOf(clientId));
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=require_link_password", e);
        }

        Client updated = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        return visibleResponse(updated, null, callerUserId, workspaceId);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public ClientResponse setAcceptsRequests(String callerUserId, String workspaceId, Integer clientId,
                                             SetClientAcceptsRequestsRequest request) {
        // Same IDOR order, profile-admin rule and plan write lock as renameClient.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        entitlementsService.assertWriteAllowed(profileId);

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(target.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }

        boolean acceptsRequests = request.getAcceptsRequests();
        clientAdminService.setAcceptsRequests(clientId, acceptsRequests);

        try {
            auditLogService.record(workspaceId, profileId, callerUserId,
                    acceptsRequests ? "crm.client_requests_enabled" : "crm.client_requests_disabled",
                    "Client", String.valueOf(clientId));
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=accepts_requests", e);
        }

        Client updated = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        return visibleResponse(updated, null, callerUserId, workspaceId);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public ClientResponse setBrandFolder(String callerUserId, String workspaceId, Integer clientId,
                                        SetBrandFolderRequest request) {
        // Same IDOR order, profile-admin rule and plan write lock as setAcceptsRequests.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        requireProfileAdmin(callerUserId, profileId);
        entitlementsService.assertWriteAllowed(profileId);

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(target.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }
        if (target.getParentId() != null) {
            throw new AppException(ErrorCode.CRM_CLIENT_GROUP_ROOT_ONLY);
        }

        // A folder id from another agency must not be writable through this workspace — same scope check as
        // everything else here, and an unknown id is "not found", never someone else's row.
        String folderId = request.getBrandFolderId() == null || request.getBrandFolderId().isBlank()
                ? null : request.getBrandFolderId();
        if (folderId != null && brandFolderRepository.findByIdAndProfileId(folderId, profileId).isEmpty()) {
            throw new AppException(ErrorCode.BRAND_FOLDER_NOT_FOUND);
        }
        clientAdminService.setBrandFolder(clientId, folderId);

        try {
            auditLogService.record(workspaceId, profileId, callerUserId, "crm.client_group_changed",
                    "Client", String.valueOf(clientId));
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=group", e);
        }

        Client updated = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        return visibleResponse(updated, null, callerUserId, workspaceId);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public ClientBriefResponse getBrief(String callerUserId, String workspaceId, Integer clientId) {
        // Same order as getClients: verifyAccess before any read of the Workspace row. Editors read the brief of a
        // project in their scope; an EDIT_BRIEF grant covering the project opens the read too (who may write it may read it).
        WorkspaceRole role = editorClientScope.requireMember(callerUserId, workspaceId);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));
        if (!projectEditGuard.canEdit(callerUserId, workspaceId, ProjectEditGuard.EditKind.BRIEF, clientId)) {
            editorClientScope.requireVisible(callerUserId, workspaceId, role, profileId, clientId);
        }
        clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        // Video review R3 (Q1 = C): THIS workspace's brief only. No row = no brief — never the old shared Client.brief.
        return toBriefResponse(clientId, workspaceId,
                projectBriefRepository.findByClientIdAndWorkspaceId(clientId, workspaceId).orElse(null));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public ClientBriefResponse setBrief(String callerUserId, String workspaceId, Integer clientId,
                                        SetClientBriefRequest request) {
        // D1 (V02): Owner always; anyone else only with EDIT_BRIEF covering this project in THIS workspace (1103 otherwise).
        // The brief belongs to the workspace now (Q1 = C), so the Profile ADMIN rule of the shared tree no longer applies.
        ProjectEditGuard.EditContext ctx = projectEditGuard.requireEdit(callerUserId, workspaceId,
                ProjectEditGuard.EditKind.BRIEF, List.of(clientId));
        String profileId = ctx.profileId();

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));
        if (!ACTIVE_STATUS.equals(target.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_ACTIVE);
        }
        if (request.getBaseRevision() == null || request.getBaseRevision() < 0) {
            throw new AppException(ErrorCode.BAD_REQUEST, "baseRevision");
        }

        // V01 autosave: compare-and-set on the revision. The first save of a workspace's brief inserts revision 1; every
        // later one applies only while the stored revision is still the caller's. Zero rows = someone saved in between:
        // 1616 with the current brief, and nothing is overwritten.
        String brief = request.getBrief() == null || request.getBrief().isBlank() ? null : request.getBrief();
        long base = request.getBaseRevision();
        LocalDateTime now = LocalDateTime.now(clock);
        int written = base == 0
                ? projectBriefRepository.insertFirst(clientId, workspaceId, profileId, brief, now, callerUserId)
                : 0;
        if (written == 0) {
            written = projectBriefRepository.updateIfRevision(clientId, workspaceId, brief, base, now, callerUserId);
        }
        if (written == 0) {
            throw new xyz.hustlytasker.crm.service.BriefRevisionConflictException(toBriefResponse(clientId, workspaceId,
                    projectBriefRepository.findByClientIdAndWorkspaceId(clientId, workspaceId).orElse(null)));
        }

        try {
            auditLogService.record(workspaceId, profileId, callerUserId, "crm.client_brief_updated",
                    "Client", String.valueOf(clientId));
        } catch (RuntimeException e) {
            log.warn("crm.client.audit_write_failed action=brief", e);
        }

        return toBriefResponse(clientId, workspaceId,
                projectBriefRepository.findByClientIdAndWorkspaceId(clientId, workspaceId).orElse(null));
    }

    private static ClientBriefResponse toBriefResponse(Integer clientId, String workspaceId,
                                                       xyz.hustlytasker.crm.entity.ProjectWorkspaceBrief row) {
        return ClientBriefResponse.builder()
                .clientId(clientId)
                .workspaceId(workspaceId)
                .brief(row == null ? null : row.getContent())
                .revision(row == null ? 0L : row.getRevision())
                .updatedAt(row == null ? null : row.getUpdatedAt())
                .updatedById(row == null ? null : row.getUpdatedById())
                .build();
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /**
     * AF B2 (OPEN_ITEMS N46 (a), chốt 2026-09-12): cây client là của CẢ profile — mọi workspace dùng chung — nên mọi đường GHI đòi
     * Profile ADMIN, không chỉ ADMIN của một workspace. Đứng SAU {@code verifyAccess} workspace (chống dò id: người ngoài nhận 1103
     * trước khi tới đây) và TRƯỚC khoá ghi theo gói. Đọc giữ Workspace ADMIN — người lập hoá đơn phải chọn được client.
     */
    private void requireProfileAdmin(String callerUserId, String profileId) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
    }

    // D8 — BFS từng cấp bằng method đọc đã có sẵn (findByProfileIdAndParentIdAndStatus), không method mới.
    // Chấp nhận N+1 truy vấn cho cây sâu (residual risk đã ghi ở checklist Giai đoạn F) — hành động admin,
    // tần suất thấp, không bằng chứng nào về cây sâu trong dữ liệu thật (§0 recon).
    /**
     * BFS toàn bộ subtree của {@code root} theo một {@code status} duy nhất, <b>kể cả chính {@code root}</b>
     * (caller đã kiểm status của nó trước khi gọi). Trả về entity chứ không chỉ id, vì cả hai caller đều
     * cần {@code name}/{@code parentId} của từng node để kiểm trùng tên.
     *
     * <p>P6 Giai đoạn B — tham số hoá từ {@code collectActiveSubtreeIds}: diagram P6 msg#5 gọi
     * {@code collectClientSubtreeIds(id, SOFT_DELETED)}, tức <b>cùng một hàm với tham số status khác</b>,
     * không phải một hàm thứ hai. {@code deleteClient} truyền {@code ACTIVE}, {@code restoreClient} truyền
     * {@code SOFT_DELETED}.
     *
     * <p>⚠️ Lọc theo status là <b>có chủ đích, ở cả hai chiều</b>: xoá thì không đụng tới nhánh con đã nằm
     * sẵn trong thùng rác từ trước, và khôi phục thì không kéo lên một nhánh {@code MERGED} (state diagram
     * P6: {@code MERGED} "không hiện trong UI, giữ làm rollback" — D9 của checklist, để nguyên).
     */
    private List<Client> collectSubtree(String profileId, Client root, String status) {
        List<Client> result = new ArrayList<>();
        Deque<Integer> queue = new ArrayDeque<>();
        result.add(root);
        queue.add(root.getId());
        while (!queue.isEmpty()) {
            Integer current = queue.poll();
            List<Client> children = clientRepository
                    .findByProfileIdAndParentIdAndStatus(profileId, current, status);
            for (Client child : children) {
                result.add(child);
                queue.add(child.getId());
            }
        }
        return result;
    }

    private static ProjectSummaryResponse toProjectSummary(Project p) {
        return ProjectSummaryResponse.builder()
                .id(p.getId())
                .name(p.getName())
                .code(p.getCode())
                .createdAt(p.getCreatedAt())
                .build();
    }

    private Workspace loadActiveWorkspace(String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        return workspace;
    }

    // `Client` ở lại Profile-scoped (checklist §0 schema facts) — mọi endpoint crm nhận workspaceId qua
    // path (đúng khuôn mọi Fxx khác) rồi tự resolve sang profileId, cùng FinanceProfileResolver (F14).
    // PAYROLL_PROFILE_UNRESOLVED tái dùng nguyên trạng — mã module-neutral, không mint bản sao cho crm.
    private String resolveProfileId(Workspace workspace) {
        if (workspace.getProfileId() == null) {
            throw new AppException(ErrorCode.PAYROLL_PROFILE_UNRESOLVED);
        }
        return workspace.getProfileId();
    }

    /**
     * P6 Giai đoạn B — {@code excludeId} (một id) → {@code excludeIds} (một tập). {@code restoreClient} nay
     * khôi phục cả subtree nên nó phải loại <b>toàn bộ</b> tập đang khôi phục ra khỏi phép so, không chỉ
     * node gốc. {@code createClient} truyền {@link Set#of()}.
     *
     * <p>⚠️ Chỉ soi sibling <b>ACTIVE</b>, nên nó <b>không</b> bắt được hai node cùng tên nằm ngay trong
     * tập đang khôi phục — {@code restoreClient} có một phép kiểm thứ hai riêng cho ca đó.
     */
    private boolean isDuplicateName(String profileId, String normalizedName, Integer parentId,
                                    Set<Integer> excludeIds) {
        List<Client> siblings = parentId == null
                ? clientRepository.findByProfileIdAndParentIdIsNullAndStatus(profileId, ACTIVE_STATUS)
                : clientRepository.findByProfileIdAndParentIdAndStatus(profileId, parentId, ACTIVE_STATUS);
        return siblings.stream()
                .filter(c -> !excludeIds.contains(c.getId()))
                .anyMatch(c -> normalize(c.getName()).equals(normalizedName));
    }

    private static String normalize(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase();
    }

    private ClientResponse toResponseWithSubsidiaries(Client root, String callerUserId, String workspaceId) {
        List<ClientResponse> subsidiaries = clientRepository
                .findByProfileIdAndParentIdAndStatus(root.getProfileId(), root.getId(), ACTIVE_STATUS)
                .stream()
                .map(c -> visibleResponse(c, null, callerUserId, workspaceId))
                .toList();
        return visibleResponse(root, subsidiaries, callerUserId, workspaceId);
    }

    private boolean canSeeClientMoney(String callerUserId, String workspaceId, Integer clientId) {
        return effectiveAccessService.effective(callerUserId, workspaceId)
                .covers(xyz.hustlytasker.tenant.access.AccessPermission.VIEW_MONEY, clientId);
    }

    private ClientResponse visibleResponse(Client c, List<ClientResponse> subsidiaries, String callerUserId, String workspaceId) {
        return toResponse(c, subsidiaries, canSeeClientMoney(callerUserId, workspaceId, c.getId()));
    }

    static ClientResponse toResponse(Client c, List<ClientResponse> subsidiaries, boolean moneyVisible) {
        return ClientResponse.builder()
                .id(c.getId())
                .name(c.getName())
                .parentId(c.getParentId())
                .status(c.getStatus())
                .tier(c.getTier() == null ? null : c.getTier().name())
                .inputQuality(c.getInputQuality())
                .paymentRating(c.getPaymentRating())
                .depositBalance(moneyVisible ? c.getDepositBalance() : null)
                .acceptsRequests(c.getAcceptsRequests())
                .requireLinkPassword(Boolean.TRUE.equals(c.getRequireLinkPassword()))
                .brandFolderId(c.getBrandFolderId())
                .startDate(c.getStartDate())
                .endDate(c.getEndDate())
                .projectStage(c.getProjectStage())
                .brandKind(c.getBrandKind() == null ? null : c.getBrandKind().name())
                .logoUrl(c.getLogoUrl())
                .sample(Boolean.TRUE.equals(c.getIsSample()))
                .subsidiaries(subsidiaries)
                .build();
    }
}
