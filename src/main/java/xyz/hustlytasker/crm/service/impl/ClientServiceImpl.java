package xyz.hustlytasker.crm.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.client.service.ClientAdminService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.crm.dto.request.CreateClientRequest;
import xyz.hustlytasker.crm.dto.response.ClientResponse;
import xyz.hustlytasker.crm.repository.ProjectRepository;
import xyz.hustlytasker.crm.service.ClientService;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;

import java.text.Normalizer;
import java.util.List;

/**
 * F15 Giai đoạn C — implementation duy nhất của {@link ClientService}. Xem javadoc interface + checklist
 * §3 cụm A cho từng bước.
 */
@Service
@RequiredArgsConstructor
public class ClientServiceImpl implements ClientService {

    private static final String ACTIVE_STATUS = "ACTIVE";
    private static final String ADVISORY_LOCK_PREFIX = "crm:client-name:";

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ClientRepository clientRepository;
    private final ClientAdminService clientAdminService;
    private final ProjectRepository projectRepository;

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

    // ---- helpers ---------------------------------------------------------------------------------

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
