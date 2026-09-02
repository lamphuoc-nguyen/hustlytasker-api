package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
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
import xyz.hustlytasker.crm.dto.response.ClientDetailResponse;
import xyz.hustlytasker.crm.dto.response.ClientResponse;
import xyz.hustlytasker.crm.dto.response.ClientTrashResponse;
import xyz.hustlytasker.crm.dto.response.ProjectSummaryResponse;
import xyz.hustlytasker.crm.entity.Project;
import xyz.hustlytasker.crm.repository.ProjectRepository;
import xyz.hustlytasker.crm.service.ClientService;
import xyz.hustlytasker.portal.audit.AuditLogService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.text.Normalizer;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * F15 Giai đoạn C — implementation duy nhất của {@link ClientService}. Xem javadoc interface + checklist
 * §3 cụm A cho từng bước.
 */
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

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ClientRepository clientRepository;
    private final ClientAdminService clientAdminService;
    private final ProjectRepository projectRepository;
    private final AuditLogService auditLogService;

    @Override
    public List<ClientResponse> getClients(String callerUserId, String workspaceId) {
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
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));

        List<Client> roots = clientRepository.findByProfileIdAndParentIdIsNullAndStatus(profileId, ACTIVE_STATUS);
        return roots.stream().map(this::toResponseWithSubsidiaries).toList();
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public ClientResponse createClient(String callerUserId, String workspaceId, CreateClientRequest request) {
        // msg#11 — "verifyWorkspaceAccess(workspaceId, ADMIN)", trực tiếp (không qua tên "Finance" như
        // getClients — cùng một guard, xem note ở trên). Thứ tự: verifyAccess TRƯỚC loadActiveWorkspace,
        // cùng lý do IDOR đã ghi ở getClients.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));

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
        if (isDuplicateName(profileId, normalizedName, parentId, null)) {
            throw new AppException(ErrorCode.CRM_CLIENT_DUPLICATE_NAME);
        }

        // msg#18-19 — INSERT thật giao cho client::service (D1, client sở hữu bảng).
        Client created = clientAdminService.createClient(request.getName(), parentId, profileId);
        return toResponse(created, null);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void deleteClient(String callerUserId, String workspaceId, Integer clientId) {
        // D8 — cùng thứ tự IDOR đã lập cho getClients/createClient.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));

        // Idempotent — cùng khuôn WorkspaceServiceImpl.deleteWorkspace: xoá lại một client đã trong thùng
        // rác không làm gì thêm, không reset lại cửa sổ khôi phục.
        if (SOFT_DELETED_STATUS.equals(target.getStatus())) {
            return;
        }

        // D8 — walk toàn bộ subtree ACTIVE bằng BFS, dùng lại method đọc đã có sẵn (không method mới).
        List<Integer> subtreeIds = collectActiveSubtreeIds(profileId, clientId);

        LocalDateTime now = LocalDateTime.now();
        clientAdminService.softDeleteSubtree(subtreeIds, now, now.plusDays(RESTORE_WINDOW_DAYS));

        auditLogService.record(workspaceId, callerUserId, "crm.client_soft_deleted", "Client",
                String.valueOf(clientId));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void restoreClient(String callerUserId, String workspaceId, Integer clientId) {
        // D9 — cùng thứ tự IDOR.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));

        Client target = clientRepository.findByIdAndProfileId(clientId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_NOT_FOUND_IN_PROFILE));

        if (!SOFT_DELETED_STATUS.equals(target.getStatus())) {
            throw new AppException(ErrorCode.CRM_CLIENT_NOT_SOFT_DELETED);
        }
        if (target.getHardDeleteAfter() != null && target.getHardDeleteAfter().isBefore(LocalDateTime.now())) {
            throw new AppException(ErrorCode.CRM_CLIENT_RESTORE_WINDOW_EXPIRED);
        }

        Integer parentId = target.getParentId();
        String normalizedName = normalize(target.getName());

        // D9 — tái dùng khoá advisory D5 (cùng key derivation createClient dùng) TRƯỚC khi kiểm parent/trùng
        // tên, chặn race giữa restoreClient và một createClient/restoreClient khác cùng tên.
        projectRepository.acquireAdvisoryLock(
                ADVISORY_LOCK_PREFIX + profileId + ":" + normalizedName + ":" + parentId);

        if (parentId != null) {
            clientRepository.findByIdAndProfileId(parentId, profileId)
                    .filter(p -> ACTIVE_STATUS.equals(p.getStatus()))
                    .orElseThrow(() -> new AppException(ErrorCode.CRM_CLIENT_PARENT_NOT_ACTIVE));
        }
        if (isDuplicateName(profileId, normalizedName, parentId, clientId)) {
            throw new AppException(ErrorCode.CRM_CLIENT_DUPLICATE_NAME);
        }

        clientAdminService.restoreClient(clientId);

        auditLogService.record(workspaceId, callerUserId, "crm.client_restored", "Client",
                String.valueOf(clientId));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRED)
    public void permanentlyDeleteClient(String callerUserId, String workspaceId, Integer clientId) {
        // D10 — cùng thứ tự IDOR.
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        String profileId = resolveProfileId(loadActiveWorkspace(workspaceId));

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

        auditLogService.record(workspaceId, callerUserId, "crm.client_permanently_deleted", "Client",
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
                .map(c -> toResponse(c, null))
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
                .depositBalance(target.getDepositBalance())
                .deletedAt(target.getDeletedAt())
                .hardDeleteAfter(target.getHardDeleteAfter())
                .mergedIntoId(target.getMergedIntoId())
                .subsidiaries(subsidiaries)
                .projects(projects)
                .build();
    }

    // ---- helpers ---------------------------------------------------------------------------------

    // D8 — BFS từng cấp bằng method đọc đã có sẵn (findByProfileIdAndParentIdAndStatus), không method mới.
    // Chấp nhận N+1 truy vấn cho cây sâu (residual risk đã ghi ở checklist Giai đoạn F) — hành động admin,
    // tần suất thấp, không bằng chứng nào về cây sâu trong dữ liệu thật (§0 recon).
    private List<Integer> collectActiveSubtreeIds(String profileId, Integer rootId) {
        List<Integer> result = new ArrayList<>();
        Deque<Integer> queue = new ArrayDeque<>();
        queue.add(rootId);
        result.add(rootId);
        while (!queue.isEmpty()) {
            Integer current = queue.poll();
            List<Client> children = clientRepository
                    .findByProfileIdAndParentIdAndStatus(profileId, current, ACTIVE_STATUS);
            for (Client child : children) {
                result.add(child.getId());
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

    private boolean isDuplicateName(String profileId, String normalizedName, Integer parentId, Integer excludeId) {
        List<Client> siblings = parentId == null
                ? clientRepository.findByProfileIdAndParentIdIsNullAndStatus(profileId, ACTIVE_STATUS)
                : clientRepository.findByProfileIdAndParentIdAndStatus(profileId, parentId, ACTIVE_STATUS);
        return siblings.stream()
                .filter(c -> excludeId == null || !c.getId().equals(excludeId))
                .anyMatch(c -> normalize(c.getName()).equals(normalizedName));
    }

    private static String normalize(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase();
    }

    private ClientResponse toResponseWithSubsidiaries(Client root) {
        List<ClientResponse> subsidiaries = clientRepository
                .findByProfileIdAndParentIdAndStatus(root.getProfileId(), root.getId(), ACTIVE_STATUS)
                .stream()
                .map(c -> toResponse(c, null))
                .toList();
        return toResponse(root, subsidiaries);
    }

    private static ClientResponse toResponse(Client c, List<ClientResponse> subsidiaries) {
        return ClientResponse.builder()
                .id(c.getId())
                .name(c.getName())
                .parentId(c.getParentId())
                .status(c.getStatus())
                .tier(c.getTier() == null ? null : c.getTier().name())
                .inputQuality(c.getInputQuality())
                .paymentRating(c.getPaymentRating())
                .depositBalance(c.getDepositBalance())
                .subsidiaries(subsidiaries)
                .build();
    }
}
