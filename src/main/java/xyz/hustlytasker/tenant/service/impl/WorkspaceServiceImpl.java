package xyz.hustlytasker.tenant.service.impl;

import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.tenant.dto.response.LandingResponse;
import xyz.hustlytasker.tenant.dto.response.MarketplaceStatusResponse;
import xyz.hustlytasker.tenant.dto.response.RolloverResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceMemberResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceResponse;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.ProfileStatus;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
import xyz.hustlytasker.tenant.repository.ProfileRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceMemberRepository;
import xyz.hustlytasker.tenant.repository.WorkspaceRepository;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import xyz.hustlytasker.tenant.util.WorkspaceCycleParser;
import xyz.hustlytasker.tenant.util.WorkspaceLimitGuard;
import xyz.hustlytasker.tenant.util.WorkspaceMemberGuard;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceServiceImpl implements WorkspaceService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");

    private static final int RESTORE_WINDOW_DAYS = 30;

    private final ProfileAccessRepository profileAccessRepository;
    /** P6 C8 — chỉ để gate status của Profile trong getLanding. */
    private final ProfileRepository profileRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ProfileAccessService profileAccessService;
    private final WorkspaceMemberGuard workspaceMemberGuard;
    private final WorkspaceLimitGuard workspaceLimitGuard;
    private final RateLimitService rateLimitService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;
    /** F16 D7 - cong ghi AuditLog. Port, khong phai portal::audit truc tiep: xem javadoc TenantAuditPort. */
    private final AuditPort tenantAuditPort;
    private final ProfileQuotaPort profileQuotaPort;
    /**
     * OC D6 (OPEN_ITEMS N11, F05 A9): mọi QUYẾT ĐỊNH theo thời gian đọc bean {@code Clock} (cửa sổ khôi phục, mốc quét xoá cứng,
     * gốc của {@code hardDeleteAfter}) — {@code LocalDateTime.now()} trần không tiêm được nên biên ±1 giây không test được.
     */
    private final java.time.Clock clock;

    @Override
    public LandingResponse getLanding(String userId, String profileId) {
        // Cùng nguyên tắc chống dò UUID như B4/C2: không phân biệt "profile không tồn tại" và "không có quyền".
        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_ACCESS_DENIED));

        // P6 C8 (2026-09-04) — landing của một Profile trong thùng rác. Call site này không đi qua
        // ProfileAccessService.verifyAccess (nó cần chính đối tượng ProfileAccess để đọc role, và nhánh
        // CLIENT rẽ trước mọi thứ khác), nên gate status kiểm tại chỗ, SAU lần kiểm quyền ở trên.
        // Đây là đường mà client gọi ngay sau selectProfile — bỏ sót nó thì gate ở selectProfile chỉ
        // đẩy vấn đề lùi đúng một request.
        if (!profileRepository.existsByIdAndStatus(profileId, ProfileStatus.ACTIVE)) {
            throw new AppException(ErrorCode.PROFILE_SOFT_DELETED);
        }

        if (access.getRole() == ProfileRole.CLIENT) {
            List<Workspace> newest = workspaceRepository.findByProfileIdAndStatusOrderByCreatedAtDesc(profileId, WorkspaceStatus.ACTIVE);
            String workspaceId = newest.isEmpty() ? null : newest.get(0).getId();
            return LandingResponse.builder().workspaceId(workspaceId).role(null).build();
        }

        // F02-5: lọc theo profileId + status ngay trong query, thay vì lấy MỌI membership của user
        // trên toàn hệ thống rồi mới filter in-memory.
        WorkspaceMember topMembership = workspaceMemberRepository
                .findByUserIdInProfileWithWorkspaceStatus(userId, profileId, WorkspaceStatus.ACTIVE).stream()
                .min(Comparator.comparingInt(member -> member.getRole().ordinal()))
                .orElse(null);

        if (topMembership == null) {
            return LandingResponse.builder().workspaceId(null).role(null).build();
        }

        return LandingResponse.builder()
                .workspaceId(topMembership.getWorkspaceId())
                .role(topMembership.getRole())
                .build();
    }

    @Override
    public List<WorkspaceMemberResponse> getMembers(String userId, String workspaceId) {
        // D2: bất kỳ thành viên nào (MEMBER trở lên) cũng xem được danh sách.
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);

        return workspaceMemberRepository.findByWorkspaceId(workspaceId).stream()
                .map(WorkspaceMemberResponse::fromEntity)
                .toList();
    }

    @Override
    @Transactional
    public void deleteWorkspace(String userId, String workspaceId) {
        // D3: chỉ OWNER được soft-delete. Workspace không tồn tại cũng rơi vào cùng lỗi generic
        // (không có WorkspaceMember tương ứng) — không lộ thông tin tồn tại (C5).
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.OWNER);

        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));

        // Idempotent: xoá lại 1 workspace đã SOFT_DELETED không làm gì thêm (không reset lại cửa sổ 30 ngày).
        if (workspace.getStatus() == WorkspaceStatus.SOFT_DELETED) {
            return;
        }

        // P6 C11 (2026-09-05) — workspace đang SUSPENDED vì Profile của nó nằm trong thùng rác thì KHÔNG
        // bỏ vào thùng rác được. Hai lý do, lý do thứ hai mới là lý do thật:
        //   1. người dùng không nhìn thấy nó ở đâu cả (mọi listing lọc ACTIVE hoặc SOFT_DELETED), nên
        //      đây là một đường không ai đi qua bằng UI;
        //   2. nếu cho phép, hàng đó rời khỏi tập SUSPENDED và `restoreProfile` sẽ KHÔNG kéo nó lại —
        //      tức một thao tác vô hình biến một workspace "tạm ẩn" thành "mất khi khôi phục Profile",
        //      và nó lại rơi đúng vào tầm quét của cron hard-delete.
        // Khôi phục Profile trước, rồi mới xoá workspace.
        if (workspace.getStatus() == WorkspaceStatus.SUSPENDED) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }

        LocalDateTime now = LocalDateTime.now(clock);
        workspace.setStatus(WorkspaceStatus.SOFT_DELETED);
        workspace.setDeletedAt(now);
        workspace.setHardDeleteAfter(now.plusDays(RESTORE_WINDOW_DAYS));
        workspaceRepository.save(workspace);

        log.info("Workspace soft-deleted: id={}, by userId={}", workspaceId, userId);
        AUDIT_LOG.info("event=WORKSPACE_SOFT_DELETE userId={} workspaceId={}", userId, workspaceId);
    }

    @Override
    @Transactional
    public void restoreWorkspace(String userId, String workspaceId) {
        // D4: chỉ OWNER được khôi phục, trong cửa sổ 30 ngày.
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.OWNER);

        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));

        if (workspace.getStatus() != WorkspaceStatus.SOFT_DELETED) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_SOFT_DELETED);
        }
        if (workspace.getHardDeleteAfter() != null && workspace.getHardDeleteAfter().isBefore(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.WORKSPACE_RESTORE_WINDOW_EXPIRED);
        }
        // AF A2.3 (OPEN_ITEMS N44 (3)): khôi phục là đường GHI (đưa dữ liệu trở lại tập ACTIVE) — GRACE chỉ-đọc không được
        // làm; lỗ lách hạn mức qua thùng rác đã đóng riêng ở QuotaServiceImpl.workspaceIds (A1.5), đây chỉ là khoá ghi.
        profileQuotaPort.assertWriteAllowed(workspace.getProfileId());

        // F02-1: V4 cố ý cho phép tái dùng tên của 1 workspace đang nằm trong thùng rác (partial
        // unique index loại SOFT_DELETED ra), nhưng restore đẩy dòng cũ TRỞ LẠI tập ACTIVE — nơi
        // tên đó có thể đã bị workspace khác chiếm. Trước khi sửa, đây là 500 tái hiện được:
        // create "X" -> delete -> create lại "X" -> restore dòng cũ.
        workspace.setStatus(WorkspaceStatus.ACTIVE);
        workspace.setDeletedAt(null);
        workspace.setHardDeleteAfter(null);
        try {
            // saveAndFlush: buộc UPDATE chạy ngay để bắt vi phạm unique index đồng bộ tại đây, thay
            // vì để nổ lúc commit ngoài phạm vi try (cùng pattern D1 createWorkspace / E1 rollover).
            workspaceRepository.saveAndFlush(workspace);
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.WORKSPACE_ALREADY_EXISTS);
        }

        log.info("Workspace restored: id={}, by userId={}", workspaceId, userId);
        AUDIT_LOG.info("event=WORKSPACE_RESTORE userId={} workspaceId={}", userId, workspaceId);
    }

    @Override
    @Transactional(timeout = 30)
    public RolloverResponse rollover(String userId, String workspaceId) {
        // E1: yêu cầu tối thiểu ADMIN (không phải OWNER) theo đúng diagram.
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.ADMIN);

        Workspace source = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));

        // F02-2: verifyAccess chỉ query WorkspaceMember, không bao giờ load Workspace — và
        // WorkspaceMember vẫn tồn tại nguyên vẹn sau soft-delete, nên nếu không check ở đây thì
        // rollover được từ chính thùng rác: sinh dữ liệu ACTIVE mới từ một nguồn đã bị xoá. B2
        // invite (F03) đã vá đúng gap này, rollover là call site còn lại thực sự TẠO dữ liệu mới.
        if (source.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        // AF A2.3 (OPEN_ITEMS N44 (3)): rollover TẠO workspace mới — đường ghi nặng nhất của module mà chưa qua khoá ghi;
        // createWorkspace đã gate từ F17 E, rollover thì không. Đứng sau kiểm quyền/ACTIVE, trước mọi ghi.
        profileQuotaPort.assertWriteAllowed(source.getProfileId());

        // E2 fix: nguồn sự thật là cột cycleMonth/cycleYear có cấu trúc (V4 migration), không parse lại
        // tên hiển thị ở đây nữa — D1/migration đã chịu trách nhiệm ghi 2 cột này khi tên khớp pattern.
        if (source.getCycleMonth() == null || source.getCycleYear() == null) {
            throw new AppException(ErrorCode.WORKSPACE_ROLLOVER_INVALID_CYCLE);
        }
        YearMonth nextCycle = YearMonth.of(source.getCycleYear(), source.getCycleMonth()).plusMonths(1);
        String newName = WorkspaceCycleParser.displayName(nextCycle.getMonthValue(), nextCycle.getYear());

        // E3: trùng tên trong cùng Profile -> lỗi nghiệp vụ rõ ràng, không phải oracle bảo mật.
        boolean nameTaken = workspaceRepository.findByProfileIdAndStatus(source.getProfileId(), WorkspaceStatus.ACTIVE).stream()
                .anyMatch(w -> w.getName().equals(newName));
        if (nameTaken) {
            throw new AppException(ErrorCode.WORKSPACE_ALREADY_EXISTS);
        }

        // E4 + AF B3 (OPEN_ITEMS N46 (4), D-AF-5): workspace mới nhận MỌI OWNER của nguồn, người gọi giữ đúng role nguồn của mình.
        // Trước bản vá người gọi (tối thiểu ADMIN) thành OWNER DUY NHẤT — OWNER cũ mất quyền sở hữu tháng sau, một đường chiếm quyền
        // vòng qua yêu cầu Profile ADMIN của createWorkspace. Trần 10 workspace sở hữu (F02-3, WorkspaceLimitGuard) kiểm cho TỪNG
        // OWNER sẽ được chép; ADMIN không tính vào trần.
        WorkspaceRole callerRole = workspaceMemberRepository.findByUserIdAndWorkspaceId(userId, workspaceId)
                .map(WorkspaceMember::getRole)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        List<String> ownerIds = workspaceMemberRepository.findByWorkspaceIdAndRoleIn(workspaceId, List.of(WorkspaceRole.OWNER)).stream()
                .map(WorkspaceMember::getUserId)
                .distinct()
                .sorted()
                .toList();
        for (String ownerId : ownerIds) {
            workspaceLimitGuard.ensureCanOwnAnother(ownerId, source.getProfileId());
        }

        Workspace newWorkspace;
        try {
            // saveAndFlush: buộc INSERT thực thi ngay để bắt được vi phạm unique index đồng bộ ở đây.
            newWorkspace = workspaceRepository.saveAndFlush(Workspace.builder()
                    .name(newName)
                    .description(source.getDescription())
                    .profileId(source.getProfileId())
                    .status(WorkspaceStatus.ACTIVE)
                    .cycleMonth(nextCycle.getMonthValue())
                    .cycleYear(nextCycle.getYear())
                    .build());
        } catch (DataIntegrityViolationException e) {
            // #4 fix: partial unique index (profileId, name) WHERE status=ACTIVE (V4) là backstop DB-level
            // cho race condition double-submit rollover — E3 check ở trên không atomic với insert.
            throw new AppException(ErrorCode.WORKSPACE_ALREADY_EXISTS);
        }

        for (String ownerId : ownerIds) {
            workspaceMemberRepository.save(WorkspaceMember.builder()
                    .userId(ownerId)
                    .workspaceId(newWorkspace.getId())
                    .role(WorkspaceRole.OWNER)
                    .build());
        }
        if (!ownerIds.contains(userId)) {
            workspaceMemberRepository.save(WorkspaceMember.builder()
                    .userId(userId)
                    .workspaceId(newWorkspace.getId())
                    .role(callerRole)
                    .build());
        }

        // E5: copy Task chưa hoàn tất phụ thuộc F04 (Task lifecycle) bằng cách publish WorkspaceRolledOverEvent
        xyz.hustlytasker.tenant.event.WorkspaceRolledOverEvent event = new xyz.hustlytasker.tenant.event.WorkspaceRolledOverEvent(source.getId(), newWorkspace.getId(), userId);
        eventPublisher.publishEvent(event);
        int tasksCopied = event.getTasksCopied();

        // E7: audit log sự kiện rollover.
        AUDIT_LOG.info("event=WORKSPACE_ROLLOVER userId={} sourceWorkspaceId={} newWorkspaceId={} tasksCopied={}",
                userId, source.getId(), newWorkspace.getId(), tasksCopied);

        return RolloverResponse.builder()
                .sourceWorkspaceId(source.getId())
                .newWorkspaceId(newWorkspace.getId())
                .newWorkspaceName(newWorkspace.getName())
                .tasksCopied(tasksCopied)
                .build();
    }

    @Override
    @Transactional
    public WorkspaceResponse renameWorkspace(String callerId, String workspaceId, String newName) {
        // AF D1 (OPEN_ITEMS N48 (1)). Thứ tự như rollover: quyền (generic 1103 — kể cả chặn nhân viên khi LOCKED) → ACTIVE → khoá
        // ghi theo gói (D-AF-14). Luật tên nằm ở RenameWorkspaceRequest, y như lúc tạo (D-AF-15).
        workspaceAccessService.verifyAccess(callerId, workspaceId, WorkspaceRole.ADMIN);
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        // WorkspaceMember sống nguyên qua soft-delete (F02-2) nên verifyAccess không tự chặn workspace trong thùng rác.
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        profileQuotaPort.assertWriteAllowed(workspace.getProfileId());

        String oldName = workspace.getName();
        if (oldName.equals(newName)) {
            return WorkspaceResponse.fromEntity(workspace);
        }

        // D-AF-15: không đụng cycleMonth/cycleYear — tên chỉ là hiển thị, rollover đọc cột cấu trúc.
        workspace.setName(newName);
        try {
            // Cùng khuôn createWorkspace: partial unique index (profileId, name) WHERE status=ACTIVE (V4) là nơi DUY NHẤT quyết định
            // trùng tên — tên của workspace trong thùng rác thì tự do. saveAndFlush để vi phạm nổ tại đây, không phải lúc commit.
            workspaceRepository.saveAndFlush(workspace);
        } catch (DataIntegrityViolationException e) {
            throw new AppException(ErrorCode.WORKSPACE_ALREADY_EXISTS);
        }

        // P7 F1: BỌC — vế (a) sai (hàng Workspace còn nguyên, nhóm "update" của bảng phân loại trong javadoc AuditLogService).
        // Port audit không có cột before/after nên tên cũ/mới đi ở dòng AUTH_AUDIT ngay dưới.
        try {
            tenantAuditPort.record(workspaceId, workspace.getProfileId(), callerId, "workspace.updated", "Workspace", workspaceId);
        } catch (RuntimeException e) {
            log.warn("tenant.workspace.audit_write_failed action=workspace.updated workspaceId={}", workspaceId, e);
        }
        AUDIT_LOG.info("event=WORKSPACE_RENAMED userId={} workspaceId={} oldName={} newName={}", callerId, workspaceId, oldName, newName);

        return WorkspaceResponse.fromEntity(workspace);
    }

    @Override
    public int hardDeleteExpiredWorkspaces() {
        List<Workspace> expired = workspaceRepository.findByStatusAndHardDeleteAfterBefore(WorkspaceStatus.SOFT_DELETED, LocalDateTime.now(clock));

        int deletedCount = 0;
        for (Workspace workspace : expired) {
            int memberCount = workspaceMemberRepository.findByWorkspaceId(workspace.getId()).size();

            // F3: log đầy đủ TRƯỚC khi xoá — đây là thao tác không thể hoàn tác.
            AUDIT_LOG.info("event=WORKSPACE_HARD_DELETE workspaceId={} profileId={} name={} memberCount={}",
                    workspace.getId(), workspace.getProfileId(), workspace.getName(), memberCount);
            // P7 D11/D13 — profileId đọc TRƯỚC khi xoá; sau khi xoá, workspace.getProfileId() vẫn còn
            // trên object đã detach nhưng đọc ở đây là rõ ràng hơn, và V12 để workspaceId về null nên
            // profileId là thứ DUY NHẤT còn nói được vết audit này thuộc về ai.
            recordHardDeleteAudit(workspace.getId(), workspace.getProfileId(), memberCount);

            try {
                // F2: xử lý Task mồ côi trước khi xóa Workspace (Rating dùng FK ON DELETE RESTRICT)
                eventPublisher.publishEvent(new xyz.hustlytasker.tenant.event.WorkspaceHardDeletedEvent(workspace.getId()));

                // Mỗi delete tự commit transaction riêng (SimpleJpaRepository) — 1 workspace lỗi
                // không kéo theo rollback các workspace khác đã xoá thành công trong cùng lượt quét.
                workspaceRepository.delete(workspace);
                deletedCount++;
            } catch (DataIntegrityViolationException e) {
                // Một số bảng con dùng FK "ON DELETE RESTRICT" (Payroll, ScheduleRule, PerformanceMetric, ...)
                // chưa có JPA entity nhưng có thể đã có dữ liệu tham chiếu tới Workspace này — bỏ qua, không
                // để 1 workspace lỗi chặn cả batch; cần dọn thủ công hoặc chờ module tương ứng xử lý.
                log.error("Hard-delete failed for workspace id={} (likely FK RESTRICT dependents not yet migrated to JPA)", workspace.getId(), e);
            }
        }

        return deletedCount;
    }

    /**
     * F16 D7 — ghi vết hard-delete vào CẢ HAI nơi: bảng {@code AuditLog} và logger {@code AUTH_AUDIT}.
     *
     * <h3>Vì sao phải có vế ghi BẢNG</h3>
     * Trước lượt này, thao tác không hoàn tác được này chỉ để lại MỘT dòng SLF4J — sống đúng bằng
     * vòng đời của file log, không truy vấn được, không đứng chung chỗ với 8 call site audit đã ship của
     * {@code payroll}/{@code finance}/{@code crm}. Edge #21 của class diagram vẽ thẳng
     * {@code CronHardDeleteWorkspaces -> AuditLog}.
     *
     * <h3>Cái bẫy mà việc này suýt rơi vào, và vì sao bây giờ mới an toàn</h3>
     * msg#25 vẽ thứ tự "audit ... RỒI workspace.delete cascade". Làm đúng như vẽ với schema cũ thì
     * <b>dòng audit vừa ghi bị chính câu lệnh kế tiếp xoá</b>: {@code AuditLog_workspaceId_fkey} là
     * {@code ON DELETE CASCADE} trong baseline. Code cũ thoát bẫy này hoàn toàn do <b>tình cờ</b> — nó ghi
     * SLF4J chứ chưa ghi bảng. {@code V12__auditlog_workspaceid_set_null.sql} (G6) đổi FK đó sang
     * {@code ON DELETE SET NULL} và <b>phải đã chạy trước</b> dòng code này; đảo thứ tự hai việc đó là
     * dựng lại đúng khiếm khuyết. Với G6 đã có, cron truyền được {@code workspaceId} THẬT — không cần
     * giá trị sentinel nào — và sau khi workspace biến mất, cột đó thành NULL trong khi
     * {@code action}/{@code targetType}/{@code targetId} vẫn tự mô tả đủ chuyện gì đã xảy ra.
     *
     * <h3>Nguồn nào là CHUẨN</h3>
     * <b>Bảng {@code AuditLog} là nguồn chính thức.</b> Dòng {@code AUTH_AUDIT} ngay trên là bản sao dự
     * phòng có chủ đích, không phải một sự kiện độc lập: nó được giữ lại (không thay thế) vì nó còn mang
     * {@code name}/{@code memberCount} — những thứ sẽ biến mất cùng hàng dữ liệu và {@code AuditLog}
     * không có cột để chứa. Đếm hai dòng này là hai lần xoá là sai.
     *
     * <p><b>Cập nhật P7 (2026-09-03):</b> câu trên trước đây kể cả {@code profileId} vào danh sách
     * "AuditLog không có cột để chứa". Không còn đúng — {@code V14__auditlog_profileid.sql} đã thêm cột
     * đó và lượt ghi này điền nó. Vế SLF4J vẫn giữ nguyên vai trò dự phòng vì {@code name} và
     * {@code memberCount} thì vẫn không có chỗ chứa.
     *
     * <h3>Best-effort, và vì sao</h3>
     * Một dòng audit không ghi được không được phép chặn cả lượt quét — cùng khuôn
     * "{@code auditLog.create ... best effort}" mà msg#53 của F14 đã vẽ và {@code finance} đã dùng. Dòng
     * SLF4J ở trên đã chạy xong trước khi tới đây, nên kể cả nhánh này hỏng vẫn còn một vết.
     *
     * <p><b>P7 F1 — luật nào cho phép bọc ở đây.</b> Xem javadoc {@code AuditLogService}. Vế (a) SAI:
     * hard-delete xoá cứng {@code Workspace}, mất vết trong dữ liệu. Chỗ này được bọc vì vế (b):
     * {@code hardDeleteExpiredWorkspaces} KHÔNG có {@code @Transactional}, nên lệnh xoá đã commit trước
     * khi tới đây và việc ném chỉ làm chết cả vòng quét của cron chứ không rollback được gì. ⚠️ Đây là
     * chỗ thứ ba trong ba chỗ luật không bảo vệ được — nhưng là chỗ đỡ nhất, vì dòng SLF4J
     * {@code AUTH_AUDIT} ngay trên là vết dự phòng thật (hai chỗ {@code finance} thì không có).
     *
     * <p>{@code actorUserId = null}: cron không có người thực hiện. Đó chính là ý của chú thích
     * "{@code workspaceId SYSTEM khi cron}" trên class diagram, và cột đó vốn đã nullable
     * ({@code AuditLog_actorUserId_fkey} là {@code ON DELETE SET NULL} từ baseline).
     */
    private void recordHardDeleteAudit(String workspaceId, String profileId, int memberCount) {
        try {
            tenantAuditPort.record(workspaceId, profileId, null, "workspace.hard_deleted", "Workspace", workspaceId);
        } catch (RuntimeException e) {
            log.error("Hard-delete audit row failed for workspace id={} (memberCount={}) — dòng "
                    + "AUTH_AUDIT ngay trước đó vẫn là vết dự phòng", workspaceId, memberCount, e);
        }
    }

    @Override
    @Transactional
    public void changeMemberRole(String callerId, String workspaceId, String targetUserId, WorkspaceRole newRole) {
        // D1: yêu cầu ADMIN+ của Workspace, cùng generic WORKSPACE_ACCESS_DENIED như D2-D4.
        workspaceAccessService.verifyAccess(callerId, workspaceId, WorkspaceRole.ADMIN);

        // F03-1: "chỉ OWNER của Profile mới được cấp quyền ADMIN" là rule của HỆ THỐNG, không phải
        // của riêng luồng invite. Trước khi sửa, guard này chỉ tồn tại ở B2 bước 3 và vòng qua được
        // bằng đúng 1 request: mời với role=MEMBER (hợp lệ) rồi PATCH .../role lên ADMIN. Biến thể
        // nặng hơn là newRole=OWNER — một workspace ADMIN tự nâng chính mình lên OWNER.
        // F17 F: load Workspace vô điều kiện (trước đây chỉ ở nhánh ADMIN/OWNER) để khoá ghi theo gói cho MỌI
        // lần đổi role — ô "đổi role" của bảng rule × path. removeMember cố ý KHÔNG có guard: gỡ người là
        // hạ cấp/giải phóng ghế, chặn nó khi LOCKED chỉ giữ khách kẹt lại với trần đang vượt.
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (newRole == WorkspaceRole.ADMIN || newRole == WorkspaceRole.OWNER) {
            profileAccessService.verifyAccess(callerId, workspace.getProfileId(), ProfileRole.OWNER);
        }
        profileQuotaPort.assertWriteAllowed(workspace.getProfileId());

        WorkspaceMember target = workspaceMemberRepository.findByUserIdAndWorkspaceId(targetUserId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_MEMBER_NOT_FOUND));
        // Audit 2026-09-12: ADMIN không hạ role được một OWNER (1338).
        workspaceMemberGuard.ensureCanActOn(loadCallerMember(callerId, workspaceId), target);

        // D3: chỉ cần chặn khi thật sự hạ role khỏi OWNER — giữ nguyên/thăng lên OWNER không cần guard.
        if (newRole != WorkspaceRole.OWNER) {
            workspaceMemberGuard.ensureNotLastOwner(target);
        }

        target.setRole(newRole);
        workspaceMemberRepository.save(target);

        AUDIT_LOG.info("event=MEMBER_ROLE_CHANGED userId={} workspaceId={} newRole={} by callerId={}",
                targetUserId, workspaceId, newRole, callerId);
    }

    @Override
    @Transactional
    public void removeMember(String callerId, String workspaceId, String targetUserId) {
        // D2: ADMIN+, hard-delete WorkspaceMember (khác soft-delete/trash của Workspace ở F02).
        // AF A3: gỡ/rời thành viên là "giải phóng" — cố ý để mở kể cả khi LOCKED (cùng luật với khoá ghi, bảng rule × path F17).
        workspaceAccessService.verifyAccessIgnoringLock(callerId, workspaceId, WorkspaceRole.ADMIN);

        WorkspaceMember target = workspaceMemberRepository.findByUserIdAndWorkspaceId(targetUserId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_MEMBER_NOT_FOUND));

        // Audit 2026-09-12: ADMIN không gỡ được một OWNER (1338) — nửa sau của chuỗi chiếm quyền workspace.
        workspaceMemberGuard.ensureCanActOn(loadCallerMember(callerId, workspaceId), target);
        workspaceMemberGuard.ensureNotLastOwner(target);

        workspaceMemberRepository.delete(target);

        AUDIT_LOG.info("event=MEMBER_REMOVED userId={} workspaceId={} by callerId={}", targetUserId, workspaceId, callerId);
    }

    // verifyAccess đã chứng minh caller là member; đọc lại hàng để có role cho guard hạng (verifyAccess trả void).
    private WorkspaceMember loadCallerMember(String callerId, String workspaceId) {
        return workspaceMemberRepository.findByUserIdAndWorkspaceId(callerId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
    }

    @Override
    @Transactional
    public void leaveWorkspace(String callerId, String workspaceId) {
        // D4: tự rời, không yêu cầu ADMIN — chỉ cần đang là member. Không phải member/workspace không
        // tồn tại đều rơi vào cùng lỗi generic WORKSPACE_ACCESS_DENIED, giống pattern C5.
        WorkspaceMember member = workspaceMemberRepository.findByUserIdAndWorkspaceId(callerId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));

        workspaceMemberGuard.ensureNotLastOwner(member);

        workspaceMemberRepository.delete(member);

        AUDIT_LOG.info("event=MEMBER_LEFT userId={} workspaceId={}", callerId, workspaceId);
    }

    @Override
    public MarketplaceStatusResponse getMarketplaceStatus(String userId, String workspaceId) {
        // B1: bất kỳ thành viên nào (MEMBER trở lên) cũng xem được, giống getMembers.
        workspaceAccessService.verifyAccessIgnoringLock(userId, workspaceId, WorkspaceRole.MEMBER);

        Workspace workspace = loadActiveWorkspace(workspaceId);

        return MarketplaceStatusResponse.builder()
                .marketplaceOpen(workspace.getMarketplaceOpen())
                .build();
    }

    @Override
    @Transactional
    public MarketplaceStatusResponse toggleMarketplace(String userId, String workspaceId, boolean open) {
        // B2: chỉ ADMIN+ được đóng/mở phiên chợ.
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.ADMIN);

        // A7: chống admin bật/tắt liên tục spam cả team.
        if (!rateLimitService.isMarketplaceToggleAllowed(workspaceId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        Workspace workspace = loadActiveWorkspace(workspaceId);
        // F17 E: ĐĂNG task lên chợ là tính năng gói (MARKETPLACE_PUBLISH); nhận task thì mọi gói đều được (§2.5).
        if (open) {
            profileQuotaPort.requireFeature(workspace.getProfileId(), "MARKETPLACE_PUBLISH");
        }

        boolean oldValue = Boolean.TRUE.equals(workspace.getMarketplaceOpen());
        workspace.setMarketplaceOpen(open);
        workspaceRepository.save(workspace);

        // B3: giá trị cũ VÀ mới đều bắt buộc — thiếu giá trị cũ thì audit không trả lời được
        // "ai tắt chợ lúc nào" (chỉ biết trạng thái cuối, không biết đã đổi hay không).
        AUDIT_LOG.info("event=MARKETPLACE_TOGGLE userId={} workspaceId={} oldValue={} newValue={}",
                userId, workspaceId, oldValue, open);

        return MarketplaceStatusResponse.builder()
                .marketplaceOpen(open)
                .build();
    }

    // A6 phụ (B1/B2 helper, đã ngầm định qua AskUserQuestion 2026-08-19): tenant chưa có tương đương
    // loadActiveWorkspace của task module cho cùng vấn đề — trích thành private helper dùng chung
    // cho B1+B2 thay vì copy 2 dòng inline như rollover đang làm (rollover chỉ có 1 call site nên
    // không đáng tách; B1/B2 có 2 call site nên đáng).
    private Workspace loadActiveWorkspace(String workspaceId) {
        Workspace workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
        if (workspace.getStatus() != WorkspaceStatus.ACTIVE) {
            throw new AppException(ErrorCode.WORKSPACE_NOT_ACTIVE);
        }
        return workspace;
    }
}
