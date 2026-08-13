package xyz.hustlytasker.tenant.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.dto.response.LandingResponse;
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
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceService;
import xyz.hustlytasker.tenant.util.WorkspaceCycleParser;
import xyz.hustlytasker.tenant.util.WorkspaceMemberGuard;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceServiceImpl implements WorkspaceService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");

    private static final int RESTORE_WINDOW_DAYS = 30;
    private static final int MAX_OWNED_ACTIVE_WORKSPACES_PER_PROFILE = 10;

    private final ProfileAccessRepository profileAccessRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final WorkspaceMemberGuard workspaceMemberGuard;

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

        Set<String> activeWorkspaceIds = workspaceRepository.findByProfileIdAndStatus(profileId, WorkspaceStatus.ACTIVE).stream()
                .map(Workspace::getId)
                .collect(Collectors.toSet());

        WorkspaceMember topMembership = workspaceMemberRepository.findByUserId(userId).stream()
                .filter(member -> activeWorkspaceIds.contains(member.getWorkspaceId()))
                // WorkspaceRole khai báo OWNER, ADMIN, MEMBER -> ordinal nhỏ hơn nghĩa là quyền cao hơn.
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

        workspace.setStatus(WorkspaceStatus.ACTIVE);
        workspace.setDeletedAt(null);
        workspace.setHardDeleteAfter(null);
        workspaceRepository.save(workspace);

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
        Set<String> activeWorkspaceIdsInProfile = workspaceRepository.findByProfileIdAndStatus(source.getProfileId(), WorkspaceStatus.ACTIVE).stream()
                .map(Workspace::getId)
                .collect(Collectors.toSet());
        long ownedActiveCount = workspaceMemberRepository.findByUserId(userId).stream()
                .filter(member -> member.getRole() == WorkspaceRole.OWNER)
                .filter(member -> activeWorkspaceIdsInProfile.contains(member.getWorkspaceId()))
                .count();
        if (ownedActiveCount >= MAX_OWNED_ACTIVE_WORKSPACES_PER_PROFILE) {
            throw new AppException(ErrorCode.WORKSPACE_LIMIT_REACHED);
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

        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(userId)
                .workspaceId(newWorkspace.getId())
                .role(WorkspaceRole.OWNER)
                .build());

        // E5: copy Task chưa hoàn tất phụ thuộc F04 (Task lifecycle), chưa build — để tasksCopied=0 tạm thời.
        // TODO(F04): task.findMany(status NOT IN (Hoàn tất, Đã hủy), isArchived=false) từ source -> task.createMany vào newWorkspace.
        int tasksCopied = 0;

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
}
