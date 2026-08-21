package xyz.hustlytasker.notification.entity;

// TODO(P7): di dời nguyên package xyz.hustlytasker.tenant.notification sang module notification khi P7 build.
// Đầy đủ 18 giá trị của native Postgres enum "NotificationType" (V1__baseline.sql) để giữ DB parity —
// F03 chỉ ghi 3 giá trị WORKSPACE_INVITATION_*, phần còn lại thuộc phạm vi các module chưa build (F04, P1-P8).
public enum NotificationType {
    TASK_ASSIGNED,
    TASK_UNASSIGNED,
    TASK_STATUS_CHANGED,
    TASK_DEADLINE_APPROACHING,
    TASK_OVERDUE,
    TASK_COMMENT,
    TASK_STARTED,
    TASK_DELIVERED,
    WORKSPACE_INVITATION_ACCEPTED,
    WORKSPACE_INVITATION_DECLINED,
    WORKSPACE_INVITATION_RECEIVED,
    VIDEO_VERSION_UPLOADED,
    VIDEO_COMMENT_NEW,
    VIDEO_REVIEW_APPROVED,
    VIDEO_CHANGES_REQUESTED,
    TASK_CLIENT_SUBMITTED,
    COMMENT_ASSIGNED,
    COMMENT_RESOLVED,
    // F05 A10 (V5 migration): marketplace claim/return, kept last per the file's own "append only" convention.
    TASK_CLAIMED,
    TASK_RETURNED
}
