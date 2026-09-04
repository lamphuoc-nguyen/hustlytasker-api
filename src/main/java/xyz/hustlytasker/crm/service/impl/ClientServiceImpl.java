package xyz.hustlytasker.crm.service.impl;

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
import xyz.hustlytasker.crm.dto.response.ClientDetailResponse;
import xyz.hustlytasker.crm.dto.response.ClientResponse;
import xyz.hustlytasker.crm.dto.response.ClientTrashResponse;
import xyz.hustlytasker.crm.dto.response.ProjectSummaryResponse;
import xyz.hustlytasker.crm.dto.response.RestoreClientResponse;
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
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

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

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ClientRepository clientRepository;
    private final ClientAdminService clientAdminService;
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
        if (isDuplicateName(profileId, normalizedName, parentId, Set.of())) {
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
