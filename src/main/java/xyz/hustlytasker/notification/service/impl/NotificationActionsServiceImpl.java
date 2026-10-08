package xyz.hustlytasker.notification.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.hustlytasker.common.exception.AppException;
import xyz.hustlytasker.common.exception.ErrorCode;
import xyz.hustlytasker.notification.dto.request.UpdateNotificationPreferenceRequest;
import xyz.hustlytasker.notification.dto.response.NotificationListResponse;
import xyz.hustlytasker.notification.dto.response.NotificationPreferenceResponse;
import xyz.hustlytasker.notification.dto.response.NotificationResponse;
import xyz.hustlytasker.notification.dto.response.NotificationUnsubscribePreviewResponse;
import xyz.hustlytasker.notification.entity.EmailDigestMode;
import xyz.hustlytasker.notification.entity.Notification;
import xyz.hustlytasker.notification.entity.NotificationPreference;
import xyz.hustlytasker.notification.repository.NotificationPreferenceRepository;
import xyz.hustlytasker.notification.repository.NotificationRepository;
import xyz.hustlytasker.notification.service.CreateNotificationParams;
import xyz.hustlytasker.notification.service.NotificationActionsService;
import xyz.hustlytasker.notification.service.NotificationEmailGate;
import xyz.hustlytasker.notification.util.NotificationCursor;
import xyz.hustlytasker.notification.util.NotificationUnsubscribeTokenUtil;

import java.util.ArrayList;
import java.util.List;

/**
 * F12 Giai đoạn C — service ĐẦU TIÊN của module {@code notification}.
 *
 * <h2>Cô lập dữ liệu ở đây khác mọi module khác của dự án</h2>
 * Không có {@code WorkspaceAccessService.verifyAccess} nào trong file này, và đó không phải thiếu sót:
 * {@code Notification} KHÔNG có cột {@code workspaceId} và không implements {@code WorkspaceScopedEntity}
 * — một thông báo thuộc về một NGƯỜI. Ranh giới cô lập duy nhất là {@code userId}, nên MỌI truy vấn ở
 * đây đều đi qua một finder tự lọc theo {@code userId} ({@code findByIdAndUserId},
 * {@code findFirstPage}, {@code markAllRead}, …). Không có đường nào nhận id trần rồi tin nó.
 *
 * <h2>Audit ghi gì và không ghi gì</h2>
 * Theo đúng tiền lệ F11 ("audit là nhật ký THAY ĐỔI NGHIỆP VỤ, không phải nhật ký request"): đổi
 * preference và huỷ nhận email CÓ ghi (người dùng đổi một thiết lập bền vững, và
 * "vì sao tôi ngừng nhận thư" là câu hỏi hỗ trợ có thật). Đọc danh sách / đếm chưa đọc / đánh dấu đã
 * đọc / lưu trữ thì KHÔNG — chúng là thao tác giao diện, một dòng audit cho mỗi lần mở chuông sẽ nhấn
 * chìm những dòng thật sự cần tra. {@code clearAllArchived} thì CÓ, vì nó là xoá cứng.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationActionsServiceImpl implements NotificationActionsService {

    private static final org.slf4j.Logger AUDIT_LOG = org.slf4j.LoggerFactory.getLogger("AUTH_AUDIT");

    /** msg#34 vẽ {@code limit 20}; chặn trên để một client không kéo cả bảng về trong một lượt. */
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;

    private final NotificationRepository notificationRepository;
    private final NotificationPreferenceRepository preferenceRepository;
    private final NotificationEmailGate emailGate;
    private final NotificationUnsubscribeTokenUtil unsubscribeTokenUtil;

    // ==================================================== Nửa nội bộ (msg#7-9)

    @Override
    @Transactional
    public Notification createInternal(CreateNotificationParams params) {
        // saveAndFlush chứ không save: cổng email ngay dưới chạy một câu UPDATE theo id
        // (claimForEmail), và một dòng còn nằm trong persistence context chưa flush thì update trúng 0
        // dòng — email im lặng biến mất. Cùng lý do F09/F11 dùng saveAndFlush ở các call site của họ.
        // (claimForEmail cũng đã tự ép flush, nhưng nói tường minh ở đây thì đọc ra ngay ý định.)
        Notification saved = notificationRepository.saveAndFlush(Notification.builder()
                .userId(params.userId())
                .type(params.type())
                .title(params.title())
                .body(params.body())
                .actorId(params.actorId())
                .taskId(params.taskId())
                .metadata(params.metadata())
                .build());

        // msg#9 vẽ đây là fire-and-forget, nhưng CỐ Ý KHÔNG bọc try/catch — bài học F05
        // (TaskAdminNotifier) mà TaskAdminNotificationEvent và ReviewPipelineServiceImpl đều đã ghi:
        // cổng email chạy TRONG cùng transaction này, nên một exception từ nó đã đánh dấu transaction
        // rollback-only trước khi catch kịp chạy. Nuốt exception không cứu được dòng thông báo — nó vẫn
        // chết ở lúc commit bằng UnexpectedRollbackException, chỉ khác là chết ở chỗ khó lần ra hơn.
        //
        // Ở đây cũng không cần cứu: caller duy nhất là TaskDeadlineScheduler, vốn đã bọc try/catch ở
        // mức TỪNG TASK và gọi vào đây từ một method không có transaction — nên một task hỏng chỉ
        // rollback đúng transaction của nó, lượt quét đi tiếp. Đó là chỗ ĐÚNG để cô lập lỗi.
        emailGate.maybeSend(saved);
        return saved;
    }

    @Override
    @Transactional
    public List<Notification> createBulkInternal(List<String> userIds, CreateNotificationParams params) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        List<Notification> rows = new ArrayList<>(userIds.size());
        for (String userId : userIds) {
            rows.add(Notification.builder()
                    .userId(userId)
                    .type(params.type())
                    .title(params.title())
                    .body(params.body())
                    .actorId(params.actorId())
                    .taskId(params.taskId())
                    .metadata(params.metadata())
                    .build());
        }
        List<Notification> saved = notificationRepository.saveAll(rows);
        notificationRepository.flush();

        // Cổng email chạy cho TỪNG dòng, không phải một lần cho cả lô: preference, giờ im lặng và cờ
        // bypass đều là của từng người. Một người tắt email không được làm cả lô im lặng, và ngược lại.
        //
        // KHÔNG có try/catch quanh vòng lặp, và hệ quả phải nói thẳng: cả lô là MỘT đơn vị nguyên tử —
        // một người hỏng thì rollback tất. Cám dỗ là bọc từng vòng để "một người hỏng không dừng cả lô",
        // nhưng lời hứa đó không giữ được bên trong một transaction (xem createInternal ngay trên). Muốn
        // cô lập thật thì caller phải gọi vào đây ngoài transaction của nó, hoặc tách theo sự kiện
        // AFTER_COMMIT như TaskAdminNotificationEvent của F05 đã làm. Chưa có consumer nào trong pha này
        // nên chưa phải chọn; ghi lại để người thêm consumer đầu tiên biết mình đang chọn cái gì.
        for (Notification row : saved) {
            emailGate.maybeSend(row);
        }
        return saved;
    }

    // ==================================================== Cụm 2 — chuông (msg#29-42)

    @Override
    @Transactional(readOnly = true)
    public NotificationListResponse getNotifications(String userId, String cursor, int limit, boolean unreadOnly,
                                                     boolean archivedOnly) {
        int pageSize = normalizeLimit(limit);
        // +1 dòng để biết CÓ trang sau hay không mà không phải chạy thêm một câu count: nếu lấy về
        // pageSize+1 dòng thì dòng thừa bị cắt đi và nextCursor khác null.
        PageRequest page = PageRequest.of(0, pageSize + 1);

        // VX-NOTIFICATIONS-001: ba tab loại trừ nhau — kho lưu trữ là một danh sách RIÊNG (mọi câu kia đều lọc
        // isArchived = false), nên archivedOnly thắng unreadOnly thay vì ghép thêm một tổ hợp không có màn nào dùng.
        List<Notification> rows;
        if (cursor == null || cursor.isBlank()) {
            rows = archivedOnly
                    ? notificationRepository.findFirstPageArchived(userId, page)
                    : unreadOnly
                            ? notificationRepository.findFirstPageUnread(userId, page)
                            : notificationRepository.findFirstPage(userId, page);
        } else {
            NotificationCursor.Position position = NotificationCursor.decode(cursor);
            rows = archivedOnly
                    ? notificationRepository.findPageAfterCursorArchived(userId, position.createdAt(), position.id(), page)
                    : unreadOnly
                            ? notificationRepository.findPageAfterCursorUnread(userId, position.createdAt(), position.id(), page)
                            : notificationRepository.findPageAfterCursor(userId, position.createdAt(), position.id(), page);
        }

        boolean hasMore = rows.size() > pageSize;
        List<Notification> pageRows = hasMore ? rows.subList(0, pageSize) : rows;
        String nextCursor = hasMore ? NotificationCursor.encode(pageRows.get(pageRows.size() - 1)) : null;

        return NotificationListResponse.builder()
                .items(pageRows.stream().map(NotificationResponse::fromEntity).toList())
                // msg#36-37 trả CẢ hai trong một lượt — chuông cập nhật con số ngay lúc mở panel.
                .unreadCount(notificationRepository.countUnread(userId))
                .nextCursor(nextCursor)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public long getUnreadCount(String userId) {
        return notificationRepository.countUnread(userId);
    }

    @Override
    @Transactional
    public NotificationResponse markRead(String userId, String notificationId) {
        Notification notification = requireOwn(userId, notificationId);
        if (!notification.isRead()) {
            notification.setRead(true);
            notificationRepository.save(notification);
        }
        return NotificationResponse.fromEntity(notification);
    }

    @Override
    @Transactional
    public int markAllRead(String userId) {
        return notificationRepository.markAllRead(userId);
    }

    @Override
    @Transactional
    public NotificationResponse archive(String userId, String notificationId) {
        Notification notification = requireOwn(userId, notificationId);
        // State diagram §4: "Chưa đọc --archiveNotification (set cả isRead=true)--> Đã lưu trữ". Lưu trữ
        // một dòng chưa đọc mà không đặt isRead sẽ để lại một con số trên chuông không cách nào bấm tới
        // được — countUnread lọc isArchived = false nên nó cũng không đếm nữa, hai chỗ nói hai kiểu.
        notification.setArchived(true);
        notification.setRead(true);
        notificationRepository.save(notification);
        return NotificationResponse.fromEntity(notification);
    }

    @Override
    @Transactional
    public int clearAllArchived(String userId) {
        int deleted = notificationRepository.deleteAllArchived(userId);
        // XOÁ CỨNG (ngoại lệ có chủ đích của dự án, xem javadoc repository) nên có audit: đây là chỗ
        // duy nhất trong module này dữ liệu biến mất không khôi phục được.
        AUDIT_LOG.info("event=NOTIFICATION_ARCHIVED_CLEARED userId={} deleted={}", userId, deleted);
        return deleted;
    }

    // ==================================================== Cụm 3 — preference (msg#43-47)

    @Override
    @Transactional(readOnly = true)
    public NotificationPreferenceResponse getPreferences(String userId) {
        return preferenceRepository.findByUserId(userId)
                .map(NotificationPreferenceResponse::fromEntity)
                // Chưa có dòng nào KHÔNG phải 404 và cũng KHÔNG phải "đã tắt email" — giá trị đang có
                // hiệu lực là default của schema. Xem javadoc NotificationPreference.
                .orElseGet(NotificationPreferenceResponse::defaults);
    }

    @Override
    @Transactional
    public NotificationPreferenceResponse updatePreferences(String userId,
                                                            UpdateNotificationPreferenceRequest request) {
        boolean clearQuietHours = Boolean.TRUE.equals(request.getClearQuietHours());
        if (clearQuietHours && (request.getQuietHoursStart() != null || request.getQuietHoursEnd() != null)) {
            // Ràng buộc CHÉO giữa ba field — @Min/@Max chỉ kiểm từng field. Xem ErrorCode 1196.
            throw new AppException(ErrorCode.NOTIFICATION_QUIET_HOURS_CONFLICT);
        }

        NotificationPreference pref = loadOrCreate(userId);

        // Ngữ nghĩa PATCH: null = giữ nguyên. Bật/tắt email trên UI không được xoá giờ im lặng đã đặt.
        if (request.getEmailEnabled() != null) {
            pref.setEmailEnabled(request.getEmailEnabled());
        }
        if (request.getEmailDigestMode() != null) {
            // @Pattern đã chặn giá trị lạ ở tầng DTO (msg#43); isValid ở đây là hàng rào thứ hai cho
            // caller nội bộ nào gọi thẳng service mà không đi qua bean validation của controller.
            if (!EmailDigestMode.isValid(request.getEmailDigestMode())) {
                throw new AppException(ErrorCode.BAD_REQUEST);
            }
            pref.setEmailDigestMode(request.getEmailDigestMode());
        }
        if (clearQuietHours) {
            pref.setQuietHoursStart(null);
            pref.setQuietHoursEnd(null);
        } else {
            if (request.getQuietHoursStart() != null) {
                pref.setQuietHoursStart(request.getQuietHoursStart());
            }
            if (request.getQuietHoursEnd() != null) {
                pref.setQuietHoursEnd(request.getQuietHoursEnd());
            }
        }

        NotificationPreference saved = preferenceRepository.save(pref);
        AUDIT_LOG.info("event=NOTIFICATION_PREFERENCE_UPDATED userId={} emailEnabled={} digestMode={} "
                        + "quietHours={}-{}",
                userId, saved.isEmailEnabled(), saved.getEmailDigestMode(),
                saved.getQuietHoursStart(), saved.getQuietHoursEnd());
        return NotificationPreferenceResponse.fromEntity(saved);
    }

    // ==================================================== Cụm 4 — huỷ đăng ký (msg#69-72)

    @Override
    @Transactional(readOnly = true)
    public NotificationUnsubscribePreviewResponse previewUnsubscribe(String token) {
        String userId = requireUnsubscribeToken(token);
        boolean emailEnabled = preferenceRepository.findByUserId(userId)
                .map(NotificationPreference::isEmailEnabled)
                .orElse(true);
        return NotificationUnsubscribePreviewResponse.builder()
                .emailEnabled(emailEnabled)
                .build();
    }

    @Override
    @Transactional
    public NotificationPreferenceResponse unsubscribeByToken(String token) {
        String userId = requireUnsubscribeToken(token);

        // msg#71 upsert — CHỈ đặt emailEnabled = false, KHÔNG đụng emailDigestMode. Hai cột riêng biệt,
        // và findDigestSubscribers lọc theo cả hai chính là vì thế: một người bấm huỷ ở đây phải ngừng
        // nhận CẢ digest, dù mode của họ vẫn còn ghi HOURLY.
        NotificationPreference pref = loadOrCreate(userId);
        pref.setEmailEnabled(false);
        NotificationPreference saved = preferenceRepository.save(pref);

        AUDIT_LOG.info("event=NOTIFICATION_UNSUBSCRIBED userId={}", userId);
        // Bấm lại link cũ lần thứ hai vẫn 200 với emailEnabled=false, không phải lỗi — cùng khuôn F08 D3.
        return NotificationPreferenceResponse.fromEntity(saved);
    }

    // ==================================================== Chung

    private String requireUnsubscribeToken(String token) {
        return unsubscribeTokenUtil.verify(token)
                .orElseThrow(() -> new AppException(ErrorCode.NOTIFICATION_UNSUBSCRIBE_TOKEN_INVALID));
    }

    /**
     * IDOR — 404 ĐỒNG NHẤT cho "không tồn tại" và "của người khác". {@code findByIdAndUserId} trả
     * {@code Optional} rỗng cho cả hai, nên không có cách nào để một người dò xem một id có tồn tại hay
     * không. Cùng khuôn {@code PORTAL_TASK_COMMENT_NOT_FOUND} của F11.
     */
    private Notification requireOwn(String userId, String notificationId) {
        return notificationRepository.findByIdAndUserId(notificationId, userId)
                .orElseThrow(() -> new AppException(ErrorCode.NOTIFICATION_NOT_FOUND));
    }

    /**
     * UNIQUE {@code userId} ở DB đảm bảo tối đa một dòng, nên "tra rồi tạo nếu chưa có" là an toàn ở
     * mức nghiệp vụ này: hai request đồng thời của CÙNG một người (đổi preference ở hai tab) là kịch
     * bản hiếm, và nếu nó xảy ra thì ràng buộc UNIQUE cho ra một lỗi thật thay vì hai dòng lệch nhau —
     * hỏng to tiếng, đúng chiều an toàn.
     */
    private NotificationPreference loadOrCreate(String userId) {
        return preferenceRepository.findByUserId(userId)
                .orElseGet(() -> NotificationPreference.builder()
                        .userId(userId)
                        .emailEnabled(true)
                        .emailDigestMode(EmailDigestMode.REALTIME)
                        .build());
    }

    private static int normalizeLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIMIT;
        }
        return Math.min(limit, MAX_LIMIT);
    }
}
