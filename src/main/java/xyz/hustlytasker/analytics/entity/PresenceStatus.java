package xyz.hustlytasker.analytics.entity;

/**
 * P4 {@code B5} — hai trạng thái mà một UI thật sự gửi được.
 *
 * <p><b>Đây KHÔNG phải kiểu của cột DB.</b> {@code UserPresence.status} là {@code text} và vẫn là
 * {@code String} trong Java (xem javadoc {@link UserPresence}); enum này chỉ dùng để <b>kẹp đầu
 * vào</b> ở tầng service. Cột có thể chứa giá trị khác do dữ liệu cũ hoặc do {@code DEFAULT
 * 'OFFLINE'}; đường ĐỌC vì thế không được giả định giá trị đọc lên nằm trong enum này.
 *
 * <h2>Vì sao chỉ có hai giá trị trong khi hệ cũ khai bốn</h2>
 * Union type của {@code pingHeartbeat} phía hệ cũ là {@code 'ONLINE' | 'AWAY' | 'BUSY' | 'OFFLINE'},
 * nhưng chính state diagram của P4 ghi rõ: <i>"{@code BUSY} và {@code OFFLINE} có trong union type
 * nhưng KHÔNG UI nào gửi"</i> — {@code PresenceTracker} chỉ gửi {@code ONLINE}/{@code AWAY}. Build
 * một trạng thái không ai tạo ra được là thêm bề mặt không ai kiểm chứng, nên quyết định {@code D3}
 * là không build; {@code P4-5} ghi lại lý do.
 *
 * <p>Hệ quả quan sát được: một client cũ gửi {@code BUSY} sẽ nhận lỗi rõ ràng
 * ({@code PRESENCE_STATUS_INVALID}) thay vì âm thầm ghi một trạng thái không màn hình nào hiển thị.
 * Không client nào trong hệ cũ gửi giá trị đó, nên đây không phải thay đổi hành vi người dùng.
 */
public enum PresenceStatus {
    ONLINE,
    AWAY
}
