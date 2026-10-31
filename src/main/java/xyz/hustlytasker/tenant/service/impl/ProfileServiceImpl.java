package xyz.hustlytasker.tenant.service.impl;

import xyz.hustlytasker.tenant.quota.ProfileQuotaPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import xyz.hustlytasker.auth.service.RateLimitService;
import xyz.hustlytasker.auth.util.JwtUtil;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.tenant.dto.request.CreateProfileRequest;
import xyz.hustlytasker.tenant.dto.request.CreateWorkspaceRequest;
import xyz.hustlytasker.media.service.ImageVariant;
import xyz.hustlytasker.media.service.MediaService;
import xyz.hustlytasker.tenant.dto.request.UpdateProfileSettingsRequest;
import xyz.hustlytasker.tenant.dto.response.ProfileSettingsResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileMemberResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileResponse;
import xyz.hustlytasker.tenant.dto.response.ProfileTrashResponse;
import xyz.hustlytasker.tenant.dto.response.SelectProfileResponse;
import xyz.hustlytasker.tenant.dto.response.WorkspaceResponse;
import xyz.hustlytasker.tenant.entity.PortalAppearance;
import xyz.hustlytasker.tenant.entity.Profile;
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
import xyz.hustlytasker.common.audit.AuditPort;
import xyz.hustlytasker.tenant.service.ProfileService;
import xyz.hustlytasker.tenant.util.WorkspaceCycleParser;
import xyz.hustlytasker.tenant.util.WorkspaceLimitGuard;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class ProfileServiceImpl implements ProfileService {

    private static final Logger AUDIT_LOG = LoggerFactory.getLogger("AUTH_AUDIT");

    private final ProfileRepository profileRepository;
    private final ProfileAccessRepository profileAccessRepository;
    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final JwtUtil jwtUtil;
    private final RateLimitService rateLimitService;
    private final ProfileAccessService profileAccessService;
    private final MediaService mediaService;
    private final UserRepository userRepository;
    private final WorkspaceLimitGuard workspaceLimitGuard;

    /**
     * P6 C7 — cổng ghi AuditLog của {@code tenant}. Port, không phải {@code portal::audit} trực tiếp:
     * xem javadoc {@link TenantAuditPort} (một cạnh {@code tenant -> portal} đóng vòng phụ thuộc và
     * {@code ModulithTest} từ chối thẳng).
     */
    private final AuditPort tenantAuditPort;

    /**
     * P6 D5 / OPEN_ITEMS N11 — bean {@code Clock} của F05 A9, dùng cho <b>cả hai nửa</b> của cửa sổ 30
     * ngày: {@link #deleteProfile} <b>ghi</b> {@code hardDeleteAfter}, {@link #restoreProfile}
     * <b>đọc</b> nó để quyết định. Viết đúng ngay từ đầu ở đây là để không lặp lại {@code P6-9}, nơi
     * nửa GHI dùng {@code LocalDateTime.now()} trần suốt một vòng và làm ba test biên phải
     * {@code setHardDeleteAfter} thẳng trên entity mới chạy được.
     */
    private final Clock clock;
    private final ProfileQuotaPort profileQuotaPort;

    /**
     * C2/C5 — cửa sổ khôi phục 30 ngày, nguyên văn state diagram P6
     * ({@code SOFT_DELETED (hardDeleteAfter = now+30d)}). Cùng con số
     * {@code WorkspaceServiceImpl.RESTORE_WINDOW_DAYS} và {@code ClientServiceImpl.RESTORE_WINDOW_DAYS};
     * ba hằng số riêng vì ba module không được import hằng của nhau, không phải vì ba chính sách.
     */
    private static final int RESTORE_WINDOW_DAYS = 30;

    @Override
    @Transactional
    public ProfileResponse createProfile(String userId, CreateProfileRequest request) {
        // G1: chống spam tạo Profile hàng loạt, key theo userId.
        if (!rateLimitService.isProfileCreateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }

        Profile profile = profileRepository.save(Profile.builder()
                .name(request.getName())
                .build());

        profileAccessRepository.save(ProfileAccess.builder()
                .userId(userId)
                .profileId(profile.getId())
                .role(ProfileRole.OWNER)
                .build());

        log.info("Profile created: id={}, ownerId={}", profile.getId(), userId);
        AUDIT_LOG.info("event=PROFILE_CREATE userId={} profileId={}", userId, profile.getId());
        return ProfileResponse.fromEntity(profile, ProfileRole.OWNER);
    }

    @Override
    public List<ProfileResponse> getMyProfiles(String userId) {
        List<ProfileAccess> accesses = profileAccessRepository.findByUserId(userId);
        if (accesses.isEmpty()) {
            return List.of();
        }

        java.util.Map<String, ProfileRole> roleByProfileId = accesses.stream()
                .collect(java.util.stream.Collectors.toMap(ProfileAccess::getProfileId, ProfileAccess::getRole));

        // P6 C8 — lọc SOFT_DELETED ra khỏi bộ chuyển Profile. Đây là đường mà mọi client dựng danh sách
        // "profile của tôi"; bỏ sót nó thì một profile trong thùng rác vẫn chọn được, tức toàn bộ gate
        // của verifyAccess chỉ là một cái 403 bất ngờ sau khi người dùng đã bấm. Thùng rác có đường
        // RIÊNG (getMyTrashedProfiles), không trộn vào đây.
        List<String> profileIds = List.copyOf(roleByProfileId.keySet());
        return profileRepository.findAllById(profileIds).stream()
                .filter(profile -> profile.getStatus() == ProfileStatus.ACTIVE)
                .map(profile -> ProfileResponse.fromEntity(profile, roleByProfileId.get(profile.getId())))
                .toList();
    }

    @Override
    public List<WorkspaceResponse> getProfileWorkspaces(String userId, String profileId) {
        // Không phân biệt "profile không tồn tại" và "không có quyền" — tránh chặn dò UUID (B4).
        ProfileRole role = profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .map(ProfileAccess::getRole)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_NOT_FOUND));
        // P6 C8 — call site không đi qua ProfileAccessService.verifyAccess (nó dùng mã PROFILE_NOT_FOUND
        // riêng để chặn dò UUID), nên gate status phải kiểm tại chỗ. Sau lần kiểm quyền ở trên, cùng lý
        // lẽ thứ tự đã ghi trong ProfileAccessServiceImpl.
        ensureProfileActive(profileId);

        List<Workspace> active = workspaceRepository.findByProfileIdAndStatus(profileId, WorkspaceStatus.ACTIVE);
        // Every folder's name is for the agency's owners and admins. Anyone else gets the folders they are in: an agency
        // invite (V109) reaches people who work in one folder, or in none yet.
        if (role.isAtLeast(ProfileRole.ADMIN)) {
            return active.stream().map(WorkspaceResponse::fromEntity).toList();
        }
        Set<String> theirs = workspaceMemberRepository.findByUserIdInProfile(userId, profileId).stream()
                .map(WorkspaceMember::getWorkspaceId)
                .collect(Collectors.toSet());
        return active.stream().filter(workspace -> theirs.contains(workspace.getId())).map(WorkspaceResponse::fromEntity).toList();
    }

    @Override
    public SelectProfileResponse selectProfile(String userId, String role, Integer sessionVersion, String profileId,
                                               String sessionId, String impersonatorId) {
        // 403 generic — không phân biệt "profileId không tồn tại" và "không có ProfileAccess" (C2).
        boolean hasAccess = profileAccessRepository.existsByUserIdAndProfileId(userId, profileId);
        if (!hasAccess) {
            throw new AppException(ErrorCode.PROFILE_ACCESS_DENIED);
        }
        // P6 C8 — chỗ QUAN TRỌNG NHẤT của mục này: nếu thiếu, người dùng cầm được một access token có
        // claim activeProfileId trỏ vào một profile trong thùng rác, và mọi endpoint downstream nào tin
        // claim đó mà không tự kiểm sẽ làm việc trên một tenant đã bị xoá.
        ensureProfileActive(profileId);

        // r3-final — a token without `sid` was minted before QA VQ-08: the JWT filter accepts it only for one access-token
        // lifetime after its `iat`. Re-signing it (fresh `iat`, still no `sid`) moved that window, so a switch every 14 minutes
        // kept it alive forever, out of logout's reach. No new token is minted from one: 1005 (401) — the web client and the
        // mobile app refresh on 401, which mints a token naming its sign-in, and retry. Checked after the access checks above,
        // so a caller without access still gets the same generic answer.
        if (sessionId == null) {
            throw new AppException(ErrorCode.INVALID_TOKEN);
        }

        // Chỉ re-sign access token ngắn hạn với claim activeProfileId mới — không đụng tới
        // session/refresh token hiện có (giữ nguyên thiết bị đang đăng nhập).
        // QA VQ-08: carry the sign-in (`sid`) and the impersonator over. Without them the re-signed token was "legacy": not ended
        // by logout, and re-signable from itself forever; and an impersonation lost its marker (and its blocks) on a switch.
        String newAccessToken = jwtUtil.generateAccessToken(userId, role, sessionVersion, profileId, impersonatorId, sessionId, null);

        return SelectProfileResponse.builder()
                .accessToken(newAccessToken)
                .activeProfileId(profileId)
                .build();
    }

    @Override
    @Transactional
    public WorkspaceResponse createWorkspace(String userId, String profileId, CreateWorkspaceRequest request) {
        // D1: chỉ OWNER/ADMIN của Profile mới được tạo Workspace mới trong Profile đó (D6: dùng chung 1 chỗ verify).
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.ADMIN);

        // G1: chống spam tạo Workspace hàng loạt, key theo userId.
        if (!rateLimitService.isWorkspaceCreateAllowed(userId)) {
            throw new AppException(ErrorCode.TOO_MANY_REQUESTS);
        }
        // F17 E: khoá ghi theo gói (workspace KHÔNG giới hạn số lượng theo gói — Q-A2-3 — chỉ khoá khi GRACE/LOCKED).
        profileQuotaPort.assertWriteAllowed(profileId);

        // F02-3: trần 10 Workspace ACTIVE/Profile trước đây chỉ enforce ở rollover (E1), nên chạm
        // trần rồi chỉ cần chuyển sang endpoint này là tạo tiếp được. Rate limit ở trên giới hạn
        // TỐC ĐỘ, không giới hạn TỔNG SỐ — hai thứ khác nhau.
        workspaceLimitGuard.ensureCanOwnAnother(userId, profileId);

        // E2 fix: best-effort ghi cycleMonth/cycleYear ngay lúc tạo nếu tên khớp "Tháng M/YYYY",
        // để rollover sau này không phải parse lại tên hiển thị (nguồn sự thật là cột có cấu trúc).
        var cycle = WorkspaceCycleParser.parse(request.getName()).orElse(null);

        Workspace workspace;
        try {
            // saveAndFlush (không phải save): buộc INSERT thực thi ngay để bắt được vi phạm unique index
            // đồng bộ ở đây — save() một mình có thể hoãn INSERT tới lúc transaction commit.
            workspace = workspaceRepository.saveAndFlush(Workspace.builder()
                    .name(request.getName())
                    .description(request.getDescription())
                    .profileId(profileId)
                    .cycleMonth(cycle == null ? null : cycle.month())
                    .cycleYear(cycle == null ? null : cycle.year())
                    .build());
        } catch (DataIntegrityViolationException e) {
            // #4 fix: partial unique index (profileId, name) WHERE status=ACTIVE (V4) là backstop DB-level
            // cho race condition double-submit — check tên trùng ở tầng app không atomic với insert.
            throw new AppException(ErrorCode.WORKSPACE_ALREADY_EXISTS);
        }

        workspaceMemberRepository.save(WorkspaceMember.builder()
                .userId(userId)
                .workspaceId(workspace.getId())
                .role(WorkspaceRole.OWNER)
                .build());

        // Payroll period round A2 (owner Q2, 2026-10-12): periods are created by hand only — a new workspace starts with no
        // payroll period, its tasks go to "Tasks without a period" until the admin creates one.

        log.info("Workspace created: id={}, profileId={}, creatorId={}", workspace.getId(), profileId, userId);
        AUDIT_LOG.info("event=WORKSPACE_CREATE userId={} profileId={} workspaceId={}", userId, profileId, workspace.getId());
        // The activity log lists who created a folder (BUG-S2-011). The audit row is written in its own transaction and
        // references the workspace, so it goes in once this one has committed; best-effort, like the rename's row.
        String createdId = workspace.getId();
        Runnable audit = () -> {
            try {
                tenantAuditPort.record(createdId, profileId, userId, "workspace.created", "Workspace", createdId);
            } catch (RuntimeException e) {
                log.warn("tenant.workspace.audit_write_failed action=workspace.created workspaceId={}", createdId, e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    audit.run();
                }
            });
        } else {
            audit.run();
        }
        return WorkspaceResponse.fromEntity(workspace);
    }

    @Override
    public List<WorkspaceResponse> getWorkspaceTrash(String userId, String profileId) {
        // P6 H9 (2026-09-05, chủ dự án chốt `Q7`/`P6-22`) — ĐỔI TRỤC: thùng rác Workspace nay theo quyền
        // sở hữu WORKSPACE, không theo ProfileRole.OWNER nữa (luật D5 cũ của F02).
        //
        // Vì sao: `deleteWorkspace` và `restoreWorkspace` đòi WorkspaceRole.OWNER, còn đường LIỆT KÊ này
        // lại đòi ProfileRole.OWNER — hai vai không bao nhau (ProfileAccess và WorkspaceMember là hai
        // bảng riêng). Hệ quả cũ: người xoá được thì không nhìn thấy, người nhìn thấy thì không khôi phục
        // được. Nay cả ba đường cùng một trục.
        //
        // Guard ở đây hạ xuống CLIENT (mức thấp nhất) và chỉ còn hai việc: chặn dò profileId, và nhận gate
        // ACTIVE của C8. Việc lọc thật nằm trong query — caller chỉ thấy workspace mình là OWNER.
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.CLIENT);

        return workspaceMemberRepository.findTrashedWorkspacesOwnedBy(
                        userId, profileId, WorkspaceRole.OWNER, WorkspaceStatus.SOFT_DELETED).stream()
                .map(WorkspaceResponse::fromEntity)
                .toList();
    }

    // ── P6 Giai đoạn C · lane Profile (Q-P6-1 = (a): soft-delete + restore + trash-list, KHÔNG cron) ──

    @Override
    @Transactional
    public void deleteProfile(String userId, String profileId) {
        // C2 — "chỉ OWNER", nguyên văn state diagram P6. verifyAccessAllowingTrashed chứ không
        // verifyAccess: cổng ACTIVE của C8 sẽ biến lần xoá thứ hai thành lỗi 1227, phá hợp đồng
        // idempotent bên dưới.
        profileAccessService.verifyAccessAllowingTrashed(userId, profileId, ProfileRole.OWNER);

        Profile profile = profileRepository.findById(profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_ACCESS_DENIED));

        // Idempotent — cùng khuôn WorkspaceServiceImpl.deleteWorkspace: KHÔNG reset cửa sổ 30 ngày.
        if (profile.getStatus() == ProfileStatus.SOFT_DELETED) {
            return;
        }

        // C3 ⚠️ — guard "profile cuối cùng". SUY RA, không có trên diagram P6; ghi rõ vì người sau đối
        // chiếu diagram sẽ không tìm thấy nó và tưởng là thừa.
        //
        // Vì sao bắt buộc: F02 dựng landing-workspace trên giả định "user luôn có ít nhất một Profile
        // vào được". Xoá cái cuối cùng để lại một tài khoản đăng nhập được nhưng GET /profiles/me trả
        // mảng rỗng, không selectProfile được, không tạo Profile mới từ trong luồng nào cả — và claim
        // activeProfileId trong access token đang cầm trỏ vào một profile vừa vào thùng rác. Không có
        // đường tự thoát, đúng hình dạng bế tắc mà P6-11 vừa trả giá ở lane Client.
        //
        // ⚠️ Guard này CHỈ bảo vệ CALLER. Một OWNER xoá profile mà thành viên khác chỉ có mỗi profile
        // đó vẫn đẩy được người ta vào đúng trạng thái trên — xem finding P6-13.
        if (profileRepository.countByStatusAccessibleBy(ProfileStatus.ACTIVE, userId) <= 1) {
            throw new AppException(ErrorCode.PROFILE_LAST_ACTIVE);
        }

        // C4 ⚠️ — state diagram còn vẽ một `isSessionLive gate` cho deleteProfileAction. Đó là khái niệm
        // của P5 · Impersonation (hiện 0 file trong repo này). CỐ Ý KHÔNG PORT: bịa một guard "gần
        // giống" ở đây là phát minh một khái niệm schema không có chỗ chứa (§1.1). Xem §6 checklist.

        // D5 — now(clock), KHÔNG now() trần: now.plusDays(30) là đầu vào DUY NHẤT của phép quyết định
        // trong restoreProfile, nên hai nửa của cùng một cổng phải đọc cùng một đồng hồ (P6-9).
        LocalDateTime now = LocalDateTime.now(clock);
        profile.setStatus(ProfileStatus.SOFT_DELETED);
        profile.setDeletedAt(now);
        profile.setHardDeleteAfter(now.plusDays(RESTORE_WINDOW_DAYS));
        // saveAndFlush, KHÔNG save: câu cascade ngay dưới là @Modifying(clearAutomatically) — nó
        // em.clear() sau khi chạy, và một Profile còn dirty lúc đó sẽ bị gỡ khỏi context cùng lệnh
        // UPDATE đang treo. Xem P6-23; repository cũng đã có flushAutomatically, đây là lớp thứ hai
        // và nó nói ra sự phụ thuộc ngay tại chỗ người đọc code nhìn thấy.
        profileRepository.saveAndFlush(profile);

        // C11 (2026-09-05, chủ dự án chốt `Q4`/`P6-13`) — Workspace của Profile này chuyển
        // ACTIVE -> SUSPENDED để thôi hiển thị ở mọi nơi. Xem javadoc `cascadeStatusForProfile` cho lý do
        // KHÔNG dùng SOFT_DELETED, và `suspendedWorkspaces` cho ranh giới "ẩn" khác "xoá".
        int suspended = workspaceRepository.cascadeStatusForProfile(
                profileId, WorkspaceStatus.ACTIVE, WorkspaceStatus.SUSPENDED);

        log.info("Profile soft-deleted: id={}, by userId={}, workspacesSuspended={}",
                profileId, userId, suspended);
        AUDIT_LOG.info("event=PROFILE_SOFT_DELETE userId={} profileId={} workspacesSuspended={}",
                userId, profileId, suspended);
        recordProfileAudit(profileId, userId, "profile.soft_deleted");
    }

    @Override
    @Transactional
    public ProfileResponse restoreProfile(String userId, String profileId) {
        // C5 — OWNER, và phải đi cửa allowingTrashed: profile đang SOFT_DELETED theo đúng định nghĩa.
        profileAccessService.verifyAccessAllowingTrashed(userId, profileId, ProfileRole.OWNER);

        Profile profile = profileRepository.findById(profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_ACCESS_DENIED));

        if (profile.getStatus() != ProfileStatus.SOFT_DELETED) {
            throw new AppException(ErrorCode.PROFILE_NOT_SOFT_DELETED);
        }
        // Cổng 30 ngày. Đối xứng CRM_CLIENT_RESTORE_WINDOW_EXPIRED / WORKSPACE_RESTORE_WINDOW_EXPIRED.
        if (profile.getHardDeleteAfter() != null
                && profile.getHardDeleteAfter().isBefore(LocalDateTime.now(clock))) {
            throw new AppException(ErrorCode.PROFILE_RESTORE_WINDOW_EXPIRED);
        }
        // AF A2.3 (OPEN_ITEMS N44 (3)): khôi phục Profile là đường GHI — GRACE chỉ-đọc không được làm. N49 / Q-AF-6 = (a) (chốt
        // 2026-09-13): profile LOCKED vì CHƯA TỪNG có gói vẫn khôi phục được — nó không mua gói được khi còn trong thùng rác
        // (billing đòi profile sống), chặn luôn là vòng khoá không lối ra. LOCKED vì gói hết hạn thì vẫn khoá như mọi đường ghi.
        profileQuotaPort.assertWriteAllowedUnlessNeverSubscribed(profileId);

        // Không có guard trùng tên nào ở cấp Profile — bảng `Profile` không có unique index trên `name`
        // và không endpoint nào từ chối hai Profile trùng tên, kể cả createProfile. Thêm một guard ở
        // đây sẽ là SIẾT một thứ người dùng đang làm được (§1.1), không phải dọn dẹp. Đây cũng là lý do
        // restoreProfile không cần khoá advisory như restoreClient: không có bất biến nào để bảo vệ.
        profile.setStatus(ProfileStatus.ACTIVE);
        profile.setDeletedAt(null);
        profile.setHardDeleteAfter(null);
        profileRepository.saveAndFlush(profile);   // cùng lý do như deleteProfile — xem P6-23

        // C11 — nghịch đảo CHÍNH XÁC của lượt xoá: chỉ SUSPENDED mới được kéo lên. Workspace mà người
        // dùng tự tay bỏ vào thùng rác đang ở SOFT_DELETED và PHẢI ở lại đó — khôi phục Profile không
        // phải là "hoàn tác mọi thứ từng xảy ra trong Profile này".
        int resumed = workspaceRepository.cascadeStatusForProfile(
                profileId, WorkspaceStatus.SUSPENDED, WorkspaceStatus.ACTIVE);

        log.info("Profile restored: id={}, by userId={}, workspacesResumed={}", profileId, userId, resumed);
        AUDIT_LOG.info("event=PROFILE_RESTORE userId={} profileId={} workspacesResumed={}",
                userId, profileId, resumed);
        recordProfileAudit(profileId, userId, "profile.restored");

        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(userId, profileId).orElse(null);
        return ProfileResponse.fromEntity(profile, access == null ? null : access.getRole());
    }

    @Override
    public List<ProfileTrashResponse> getMyTrashedProfiles(String userId) {
        // C6 — không có profileId để verifyAccess; điều kiện "caller là OWNER" nằm ngay trong query,
        // cùng lý lẽ ProfileAccessRepository.findByProfileIdAndRoleIn (F09 D1).
        return profileRepository
                .findByStatusOwnedBy(ProfileStatus.SOFT_DELETED, userId, ProfileRole.OWNER).stream()
                .map(ProfileTrashResponse::fromEntity)
                .toList();
    }

    /**
     * C7 — một dòng {@code AuditLog} cho hành động cấp Profile.
     *
     * <p><b>{@code workspaceId = null}, {@code profileId = chính nó}</b> — đây đúng là trục tenant thứ
     * hai mà {@code V14} (P7 Q-P7-6) vừa mở ra: soft-delete/restore một Profile không gắn với bất kỳ
     * workspace nào, nên trước {@code V14} dòng audit này sẽ không thuộc về ai cả.
     *
     * <p><b>BỌC try/catch — luật P7 F1 vế (a).</b> Xem javadoc {@code AuditLogService}: hàng
     * {@code Profile} vẫn nằm nguyên đó sau thao tác và {@code deletedAt}/{@code status} tự kể lại
     * chuyện đã xảy ra, nên mất một dòng audit không làm mất vết. Vế (b) thì thoả (cả hai caller đều
     * {@code @Transactional}) — nhưng luật đòi CẢ HAI mới được để trần, và mặc định là bọc.
     *
     * <p>Khối này chỉ có tác dụng vì {@code AuditLogServiceImpl.record} là {@code REQUIRES_NEW}
     * ({@code P7-15}); gỡ annotation đó ra thì dòng này lặng lẽ mất tác dụng mà không test nào đỏ.
     */
    private void recordProfileAudit(String profileId, String actorUserId, String action) {
        try {
            tenantAuditPort.record(null, profileId, actorUserId, action, "Profile", profileId);
        } catch (RuntimeException e) {
            log.warn("tenant.profile.audit_write_failed action={} profileId={}", action, profileId, e);
        }
    }

    // ─────────────────────────────────────────────────── P8 Giai đoạn D · Profile settings

    /** Trần độ dài tên Profile ở đường SỬA — xem javadoc {@link #updateProfileSettings}. */
    private static final int PROFILE_NAME_MAX_LENGTH = 50;

    @Override
    public ProfileSettingsResponse getProfileSettings(String userId, String profileId) {
        // D1 — bất kỳ vai nào (CLIENT là ordinal thấp nhất), cùng guard getProfileMembers dùng và
        // cùng điều hệ cũ đòi: chỉ cần CÓ ProfileAccess.
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.CLIENT);

        Profile profile = profileRepository.findById(profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_ACCESS_DENIED));

        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .orElse(null);

        return ProfileSettingsResponse.fromEntity(profile, access == null ? null : access.getRole());
    }

    /**
     * {@inheritDoc}
     *
     * <h2>D3 — MERGE theo khoá, và vì sao nó không phải là sự thận trọng thừa</h2>
     * Mục D4 của checklist bắt kiểm kê {@code Profile.settings} trong Neon TRƯỚC lần ghi đầu tiên, vì
     * <i>"hôm nay không code nào đọc nó, nên không ai biết trong đó đang có gì"</i>. Đã chạy
     * 2026-09-05, và câu trả lời làm mục D3 chuyển từ <b>thận trọng</b> sang <b>bắt buộc</b>:
     *
     * <pre>
     *   52 Profile, đúng 1 hàng có settings khác NULL
     *   khoá đang tồn tại: theme (string), language (string)
     *   khoá portalAccent: KHÔNG hàng nào có
     * </pre>
     *
     * {@code theme} và {@code language} <b>không thuộc P8</b>, không diagram nào vẽ, và không dòng
     * Java nào đọc. Nếu lượt ghi này thay cả map (điều mà một
     * {@code profile.setSettings(Map.of("portalAccent", x))} làm rất tự nhiên), thì lần đầu tiên chủ
     * profile đó đặt màu portal, hai khoá kia <b>biến mất vĩnh viễn</b> — không lỗi, không log, và
     * không ai biết để khôi phục vì không ai biết chúng từng tồn tại.
     *
     * <p>Nên: copy map cũ, chỉ đụng đúng khoá {@code portalAccent}, ghi lại. Mọi khoá lạ đi qua
     * nguyên vẹn. Đây cũng là lý do {@code ProfileSettingsResponse} KHÔNG trả nguyên map ra ngoài —
     * giữ nguyên thứ ta không sở hữu thì được, biến nó thành hợp đồng công khai thì không.
     *
     * <h2>Màu sai định dạng thì XOÁ khoá, không báo lỗi</h2>
     * ⚠️ Nghe như một lỗi nhưng là hành vi hệ cũ nguyên văn ({@code profile-actions.ts:376-378}):
     * regex khớp ⇒ ghi; không khớp ⇒ {@code delete base.portalAccent}. Tức gửi chuỗi rỗng hay rác
     * đều là cách "bỏ màu tuỳ chỉnh, quay về mặc định" — và đó chính là cách nút Reset của giao diện
     * cũ hoạt động. Đổi thành ném lỗi sẽ làm nút đó hỏng, tức SIẾT hành vi (§1.1).
     *
     * <h2>Trần tên 50 ký tự — và một lệch đã có sẵn trong repo</h2>
     * Hệ cũ chặn tên rỗng và tên quá 50 ({@code profile-actions.ts:362-365}). ⚠️ Nhưng
     * {@code CreateProfileRequest} của F02 cho tới <b>100</b> — tức repo Java hiện cho TẠO một tên
     * dài hơn mức chính nó cho phép SỬA. Giữ 50 ở đây (trung thành hệ cũ + diagram) và ghi finding
     * {@code P8-11}: chỗ cần siết là đường TẠO, không phải nới đường sửa. Xem finding đó cho cái bẫy
     * mà lệch này tạo ra.
     */
    @Override
    @Transactional
    public ProfileSettingsResponse updateProfileSettings(String userId, String profileId,
                                                         UpdateProfileSettingsRequest request) {
        // D2 — state diagram nguyên văn "chỉ OWNER".
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.OWNER);
        // F17 F: khoá ghi theo gói — ô "profile settings" của bảng rule × path.
        profileQuotaPort.assertWriteAllowed(profileId);

        if (request.isEmptyPatch()) {
            throw new AppException(ErrorCode.PROFILE_SETTINGS_NO_CHANGES);
        }

        Profile profile = profileRepository.findById(profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_ACCESS_DENIED));

        if (request.isNameProvided()) {
            String trimmed = request.getName() == null ? "" : request.getName().trim();
            if (trimmed.isEmpty()) {
                throw new AppException(ErrorCode.PROFILE_NAME_REQUIRED);
            }
            if (trimmed.length() > PROFILE_NAME_MAX_LENGTH) {
                throw new AppException(ErrorCode.PROFILE_NAME_TOO_LONG);
            }
            profile.setName(trimmed);
        }
        // `?? null` của hệ cũ: có mặt nhưng null ⇒ xoá. Vắng mặt ⇒ không vào nhánh này chút nào.
        if (request.isBannerUrlProvided()) {
            profile.setBannerUrl(request.getBannerUrl());
        }
        if (request.isLogoUrlProvided()) {
            profile.setLogoUrl(request.getLogoUrl());
        }
        // Each portal key merges on its own (absent = keep, null/invalid = back to default); unknown keys ride along.
        Map<String, Object> settings = profile.getSettings();
        if (request.isPortalAccentProvided()) {
            settings = PortalAppearance.with(settings, PortalAppearance.ACCENT_KEY,
                    PortalAppearance.normalizeAccent(request.getPortalAccent()));
        }
        if (request.isPortalThemeProvided()) {
            settings = PortalAppearance.with(settings, PortalAppearance.THEME_KEY,
                    PortalAppearance.normalizeTheme(request.getPortalTheme()));
        }
        if (request.isPortalShowProjectHeaderProvided()) {
            settings = PortalAppearance.with(settings, PortalAppearance.SHOW_PROJECT_HEADER_KEY,
                    request.getPortalShowProjectHeader());
        }
        if (request.isPortalHeaderCollapsedProvided()) {
            settings = PortalAppearance.with(settings, PortalAppearance.HEADER_COLLAPSED_KEY,
                    request.getPortalHeaderCollapsed());
        }
        if (request.isPortalShowAgencyBrandingProvided()) {
            settings = PortalAppearance.with(settings, PortalAppearance.SHOW_AGENCY_BRANDING_KEY,
                    request.getPortalShowAgencyBranding());
        }
        if (settings != profile.getSettings()) {
            profile.setSettings(settings);
        }

        profileRepository.save(profile);

        // D5 — tên action lấy NGUYÊN VĂN hệ cũ (`profile.updated`), không phải
        // `profile.settings_updated` mà checklist ghi. Lý do: P6 đã đặt tiền lệ khớp hệ cũ từng chữ
        // cho hai action anh em (`profile.soft_deleted`, `profile.restored`), và chuỗi này là DỮ
        // LIỆU mà bộ lọc audit của P7 hiển thị cho người dùng — dữ liệu Neon cũ đã mang tên cũ, đặt
        // tên khác sẽ tách một hành động thành hai mục trong bộ lọc. Xem `P8-12`.
        recordProfileAudit(profileId, userId, "profile.updated");

        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .orElse(null);
        return ProfileSettingsResponse.fromEntity(profile, access == null ? null : access.getRole());
    }

    @Override
    @Transactional
    public ProfileSettingsResponse updateProfileBanner(String userId, String profileId,
                                                       org.springframework.web.multipart.MultipartFile file) {
        return storeProfileImage(userId, profileId, file, ImageVariant.PROFILE_BANNER);
    }

    @Override
    @Transactional
    public ProfileSettingsResponse updateProfileLogo(String userId, String profileId,
                                                     org.springframework.web.multipart.MultipartFile file) {
        return storeProfileImage(userId, profileId, file, ImageVariant.PROFILE_LOGO);
    }

    /**
     * F2 — banner và logo dùng CHUNG guard và chung đường ghi, chỉ khác {@link ImageVariant}.
     *
     * <p>Gộp có chủ đích: hai hàm gần giống nhau là chỗ một lượt sửa guard về sau chỉ được áp cho
     * một nửa — đúng lớp lỗi "một rule một path" mà §2.5 đã trả giá 6/12 finding.
     */
    private ProfileSettingsResponse storeProfileImage(String userId, String profileId,
                                                      org.springframework.web.multipart.MultipartFile file,
                                                      ImageVariant variant) {
        // Cùng guard OWNER với updateProfileSettings — ảnh nhận diện của Profile là thứ mọi khách
        // hàng nhìn thấy, nên nó thuộc cùng nhóm quyền với việc đổi tên Profile.
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.OWNER);
        // F17 F: khoá ghi theo gói — MỘT chỗ cho cả banner lẫn logo, đúng lý do gộp ở javadoc trên.
        profileQuotaPort.assertWriteAllowed(profileId);

        Profile profile = profileRepository.findById(profileId)
                .orElseThrow(() -> new AppException(ErrorCode.PROFILE_ACCESS_DENIED));

        String url = mediaService.storeImage(variant, profileId, file);
        if (variant == ImageVariant.PROFILE_BANNER) {
            profile.setBannerUrl(url);
        } else {
            profile.setLogoUrl(url);
        }
        profileRepository.save(profile);

        // Cùng action `profile.updated` với updateProfileSettings — với người đọc nhật ký thì đổi
        // logo và đổi tên đều là "sửa Profile", và hệ cũ cũng chỉ có một tên cho cả hai (`P8-12`).
        recordProfileAudit(profileId, userId, "profile.updated");

        ProfileAccess access = profileAccessRepository.findByUserIdAndProfileId(userId, profileId)
                .orElse(null);
        return ProfileSettingsResponse.fromEntity(profile, access == null ? null : access.getRole());
    }

    /** C8 — gate dùng chung cho hai call site KHÔNG đi qua {@code ProfileAccessService.verifyAccess}. */
    private void ensureProfileActive(String profileId) {
        if (!profileRepository.existsByIdAndStatus(profileId, ProfileStatus.ACTIVE)) {
            throw new AppException(ErrorCode.PROFILE_SOFT_DELETED);
        }
    }

    @Override
    public List<ProfileMemberResponse> getProfileMembers(String userId, String profileId) {
        // Bất kỳ role nào (kể cả CLIENT, ordinal thấp nhất) đều xem được roster — chỉ cần có ProfileAccess.
        profileAccessService.verifyAccess(userId, profileId, ProfileRole.CLIENT);

        List<ProfileAccess> accesses = profileAccessRepository.findByProfileId(profileId);
        if (accesses.isEmpty()) {
            return List.of();
        }

        List<String> memberIds = accesses.stream().map(ProfileAccess::getUserId).toList();
        Map<String, User> usersById = userRepository.findAllById(memberIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        return accesses.stream()
                .map(access -> {
                    User user = usersById.get(access.getUserId());
                    return ProfileMemberResponse.fromEntity(
                            access,
                            user == null ? null : user.getUsername(),
                            user == null ? null : user.getDisplayName(),
                            user == null ? null : user.getAvatarUrl());
                })
                .toList();
    }
}
