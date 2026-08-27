package xyz.hustlytasker.review.entity;

/**
 * Hai nút khách bấm trên {@code /r/[slug]} (msg#28). KHÔNG phải kiểu của cột nào trong DB — cột thật
 * là {@link ReviewVersion#getReviewState()} ({@link ReviewState}); enum này chỉ là từ vựng của REQUEST,
 * tách riêng vì hai lý do:
 *
 * <ul>
 *   <li>{@link ReviewState} có bốn giá trị, trong đó {@code DRAFT} và {@code AWAITING_REVIEW} là
 *       trạng thái của hệ thống, KHÔNG phải thứ khách được phép yêu cầu. Nhận thẳng {@code ReviewState}
 *       trong body sẽ mở cho khách một đường đẩy version về {@code DRAFT} mà không guard nào chặn.</li>
 *   <li>Tên nút và tên trạng thái không nhất thiết đi cùng nhau mãi mãi.</li>
 * </ul>
 */
public enum GuestDecision {

    APPROVE(ReviewState.APPROVED),
    REQUEST_CHANGES(ReviewState.CHANGES_REQUESTED);

    private final ReviewState targetState;

    GuestDecision(ReviewState targetState) {
        this.targetState = targetState;
    }

    /** Trạng thái mà một cú bấm nút này nhắm tới — bảng ánh xạ DUY NHẤT giữa hai từ vựng. */
    public ReviewState targetState() {
        return targetState;
    }
}
