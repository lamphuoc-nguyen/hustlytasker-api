package xyz.hustlytasker.portal.service;

import java.time.LocalDateTime;

/**
 * P7 msg#12 — {@code build where theo filters}. Cả bốn đều tuỳ chọn; {@code null} nghĩa là "không lọc".
 *
 * <p>Khoảng {@code [from, to]} ĐÓNG hai đầu. Nếu người dùng chọn theo ngày thì tầng gọi chịu trách nhiệm
 * đẩy {@code to} tới cuối ngày — nếu không, "đến ngày 3/9" sẽ âm thầm loại mọi dòng của chính ngày 3/9.
 */
public record AuditLogFilter(String action, String actorUserId, LocalDateTime from, LocalDateTime to) {

    public static final AuditLogFilter NONE = new AuditLogFilter(null, null, null, null);
}
