package xyz.hustlytasker.portal.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.portal.dto.response.AuditActorResponse;
import xyz.hustlytasker.portal.dto.response.AuditLogResponse;
import xyz.hustlytasker.portal.entity.AuditLog;
import xyz.hustlytasker.portal.repository.AuditLogRepository;
import xyz.hustlytasker.portal.service.AuditLogFilter;
import xyz.hustlytasker.portal.service.AuditLogQueryService;
import xyz.hustlytasker.portal.util.AuditDataRedactor;
import xyz.hustlytasker.tenant.entity.ProfileRole;
import xyz.hustlytasker.tenant.entity.WorkspaceRole;
import xyz.hustlytasker.tenant.service.ProfileAccessService;
import xyz.hustlytasker.tenant.service.WorkspaceAccessService;
import xyz.hustlytasker.user.entity.User;
import xyz.hustlytasker.user.repository.UserRepository;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * P7 Giai đoạn C. Xem javadoc {@link AuditLogQueryService} cho lý do có sáu method thay vì hai.
 *
 * <h2>Guard nằm TRONG mỗi method, không ở controller</h2>
 * msg#4 "mỗi action tự guard" và msg#23 "guard lại mỗi lần gọi". Đẩy guard lên controller thì một caller
 * nội bộ tương lai — hoặc một endpoint thứ hai ai đó thêm sau — đi vòng qua nó mà không ai nhận ra. Đây
 * đúng hình dạng bug {@code PROJECT_STATE} §2.5 mô tả: luật đúng ở đường đã có, hở ở đường thêm sau.
 *
 * <h2>Actor được nạp theo LÔ, không phải từng dòng</h2>
 * {@code AuditLog.actorUserId} là khoá thô (F05 R1: không {@code @ManyToOne} xuyên module), nên tên hiển
 * thị phải tra riêng. Một trang 100 dòng mà tra từng dòng là 100 câu truy vấn; gom {@code distinct} rồi
 * một {@code findAllById} là một câu. Dòng có {@code actorUserId = null} (cron) hoặc trỏ tới user đã bị
 * xoá ({@code ON DELETE SET NULL}) thì {@code actor} là {@code null} — <b>dòng vẫn hiện</b>, đúng
 * state diagram (<i>"Actor ẩn danh — actorUserId về null"</i>).
 */
@Service
@RequiredArgsConstructor
public class AuditLogQueryServiceImpl implements AuditLogQueryService {

    private final AuditLogRepository auditLogRepository;
    private final WorkspaceAccessService workspaceAccessService;
    private final ProfileAccessService profileAccessService;
    private final UserRepository userRepository;
    private final AuditDataRedactor auditDataRedactor;

    // ---- trục workspace ------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Page<AuditLogResponse> searchWorkspaceAuditLogs(String callerUserId, String workspaceId,
                                                           AuditLogFilter filter, int page, Integer pageSize) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        AuditLogFilter f = filter == null ? AuditLogFilter.NONE : filter;
        Page<AuditLog> rows = auditLogRepository.searchByWorkspaceId(
                workspaceId, f.action(), f.actorUserId(), f.from(), f.to(), pageable(page, pageSize));
        return toResponsePage(rows);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> getWorkspaceActionTypes(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        return auditLogRepository.findDistinctActionsByWorkspaceId(workspaceId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AuditActorResponse> getWorkspaceActors(String callerUserId, String workspaceId) {
        workspaceAccessService.verifyAccess(callerUserId, workspaceId, WorkspaceRole.ADMIN);
        return auditLogRepository.findDistinctActorsByWorkspaceId(workspaceId).stream()
                .map(AuditActorResponse::from)
                .toList();
    }

    // ---- trục profile --------------------------------------------------------------------------------

    @Override
    @Transactional(readOnly = true)
    public Page<AuditLogResponse> searchProfileAuditLogs(String callerUserId, String profileId,
                                                         AuditLogFilter filter, int page, Integer pageSize) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        AuditLogFilter f = filter == null ? AuditLogFilter.NONE : filter;
        Page<AuditLog> rows = auditLogRepository.searchByProfileId(
                profileId, f.action(), f.actorUserId(), f.from(), f.to(), pageable(page, pageSize));
        return toResponsePage(rows);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> getProfileActionTypes(String callerUserId, String profileId) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        return auditLogRepository.findDistinctActionsByProfileId(profileId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<AuditActorResponse> getProfileActors(String callerUserId, String profileId) {
        profileAccessService.verifyAccess(callerUserId, profileId, ProfileRole.ADMIN);
        return auditLogRepository.findDistinctActorsByProfileId(profileId).stream()
                .map(AuditActorResponse::from)
                .toList();
    }

    // ---- dùng chung ----------------------------------------------------------------------------------

    /**
     * msg#12 {@code clamp pageSize 1..100}. <b>Kẹp, không ném lỗi</b> — diagram vẽ clamp, và một
     * {@code ?size=0} gõ tay không đáng để trả 400 trên một trang chỉ để đọc.
     *
     * <p><b>Không truyền {@code Sort}</b>: {@code order by createdAt desc} đã ghim trong chính câu JPQL
     * (xem javadoc {@code AuditLogRepository}). Thêm sort ở đây sẽ nối thêm mệnh đề thứ hai và làm thứ tự
     * phụ thuộc vào cả hai chỗ.
     */
    private static Pageable pageable(int page, Integer pageSize) {
        int size = pageSize == null
                ? DEFAULT_PAGE_SIZE
                : Math.clamp(pageSize, MIN_PAGE_SIZE, MAX_PAGE_SIZE);
        return PageRequest.of(Math.max(page, 0), size);
    }

    private Page<AuditLogResponse> toResponsePage(Page<AuditLog> rows) {
        Map<String, User> actors = loadActors(rows.getContent());
        // actorUserId null là ca ĐƯỢC VẼ, không phải ca lạ: state diagram ghi "Actor ẩn danh — actorUserId
        // về null" (cron hard-delete, và mọi dòng có actor đã bị xoá — FK là ON DELETE SET NULL). Phải
        // kiểm null TRƯỚC khi tra map: Map.of() từ chối khoá null trong get() và ném NPE, nên một trang có
        // đúng một dòng cron sẽ 500 cả trang. Test aPageWithNoActorsSkipsTheUserLookupEntirely ghim lại.
        return rows.map(row -> toResponse(row,
                row.getActorUserId() == null ? null : actors.get(row.getActorUserId())));
    }

    /** Một câu truy vấn cho cả trang, không phải một câu mỗi dòng. */
    private Map<String, User> loadActors(List<AuditLog> rows) {
        Set<String> ids = rows.stream()
                .map(AuditLog::getActorUserId)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        return userRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
    }

    private AuditLogResponse toResponse(AuditLog row, User actor) {
        return AuditLogResponse.builder()
                // msg#18 — BigInt thành String. Xem javadoc AuditLogResponse về lý do (làm tròn ở JS).
                .id(row.getId() == null ? null : String.valueOf(row.getId()))
                .workspaceId(row.getWorkspaceId())
                .profileId(row.getProfileId())
                .action(row.getAction())
                .targetType(row.getTargetType())
                .targetId(row.getTargetId())
                .actor(actor == null ? null : AuditActorResponse.builder()
                        .id(actor.getId())
                        .username(actor.getUsername())
                        .nickname(actor.getNickname())
                        .build())
                // msg#17 — KHÔNG BAO GIỜ gán thẳng hai cột này từ entity.
                .beforeData(auditDataRedactor.redact(row.getBeforeData()))
                .afterData(auditDataRedactor.redact(row.getAfterData()))
                .ipAddress(row.getIpAddress())
                .userAgent(row.getUserAgent())
                .createdAt(row.getCreatedAt())
                .build();
    }
}
