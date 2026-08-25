package xyz.hustlytasker.tenant.service.impl;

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
import xyz.hustlytasker.tenant.dto.response.LandingResponse;
import xyz.hustlytasker.tenant.dto.response.MarketplaceStatusResponse;
import xyz.hustlytasker.tenant.dto.response.RolloverResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceMemberResponse;
import xyz.hustlytasker.tenant.entity.ProfileAccess;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.Workspace;
import xyz.hustlytasker.tenant.entity.WorkspaceMember;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.entity.WorkspaceStatus;
import xyz.hustlytasker.tenant.repository.ProfileAccessRepository;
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
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ProfileAccessService profileAccessService;
    private final WorkspaceMemberGuard workspaceMemberGuard;
    private final WorkspaceLimitGuard workspaceLimitGuard;
    private final RateLimitService rateLimitService;
    private final org.springframework.context.ApplicationEventPublisher eventPublisher;

    @Override
    public LandingResponse getLanding(String userId, String profileId) {
        // Cùng nguyên tắc chống dò UUID như B4/C2: không phân biệt "profile không tồn tại" và "không có quyền".
        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_ACCESS_DENIED));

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

        LocalDateTime now = LocalDateTime.now();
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
        if (workspace.getHardDeleteAfter() != null && workspace.getHardDeleteAfter().isBefore(LocalDateTime.now())) {
            throw new AppException(ErrorCode.WORKSPACE_RESTORE_WINDOW_EXPIRED);
        }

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

        // E4: user hiện tại đang là OWNER của tối đa 10 workspace ACTIVE trong Profile này.
        // F02-3: guard này giờ nằm ở WorkspaceLimitGuard, dùng chung với D1 createWorkspace.
        workspaceLimitGuard.ensureCanOwnAnother(userId, source.getProfileId());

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

        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(userId)
                .workspaceId(newWorkspace.getId())
                .role(WorkspaceRole.OWNER)
                .build());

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
    public int hardDeleteExpiredWorkspaces() {
        List<Workspace> expired = workspaceRepository.findByStatusAndHardDeleteAfterBefore(WorkspaceStatus.SOFT_DELETED, LocalDateTime.now());

        int deletedCount = 0;
        for (Workspace workspace : expired) {
            int memberCount = workspaceMemberRepository.findByWorkspaceId(workspace.getId()).size();

            // F3: log đầy đủ TRƯỚC khi xoá — đây là thao tác không thể hoàn tác.
            AUDIT_LOG.info("event=WORKSPACE_HARD_DELETE workspaceId={} profileId={} name={} memberCount={}",
                    workspace.getId(), workspace.getProfileId(), workspace.getName(), memberCount);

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

    @Override
    @Transactional
    public void changeMemberRole(String callerId, String workspaceId, String targetUserId, WorkspaceRole newRole) {
        // D1: yêu cầu ADMIN+ của Workspace, cùng generic WORKSPACE_ACCESS_DENIED như D2-D4.
        workspaceAccessService.verifyAccess(callerId, workspaceId, WorkspaceRole.ADMIN);

        // F03-1: "chỉ OWNER của Profile mới được cấp quyền ADMIN" là rule của HỆ THỐNG, không phải
        // của riêng luồng invite. Trước khi sửa, guard này chỉ tồn tại ở B2 bước 3 và vòng qua được
        // bằng đúng 1 request: mời với role=MEMBER (hợp lệ) rồi PATCH .../role lên ADMIN. Biến thể
        // nặng hơn là newRole=OWNER — một workspace ADMIN tự nâng chính mình lên OWNER.
        if (newRole == WorkspaceRole.ADMIN || newRole == WorkspaceRole.OWNER) {
            Workspace workspace = workspaceRepository.findById(workspaceId)
                    .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_ACCESS_DENIED));
            profileAccessService.verifyAccess(callerId, workspace.getProfileId(), ProfileRole.OWNER);
        }

        WorkspaceMember target = workspaceMemberRepository.findByUserIdAndWorkspaceId(targetUserId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_MEMBER_NOT_FOUND));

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
        workspaceAccessService.verifyAccess(callerId, workspaceId, WorkspaceRole.ADMIN);

        WorkspaceMember target = workspaceMemberRepository.findByUserIdAndWorkspaceId(targetUserId, workspaceId)
                .orElseThrow(() -> new AppException(ErrorCode.WORKSPACE_MEMBER_NOT_FOUND));

        workspaceMemberGuard.ensureNotLastOwner(target);

        workspaceMemberRepository.delete(target);

        AUDIT_LOG.info("event=MEMBER_REMOVED userId={} workspaceId={} by callerId={}", targetUserId, workspaceId, callerId);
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
        workspaceAccessService.verifyAccess(userId, workspaceId, WorkspaceRole.MEMBER);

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
