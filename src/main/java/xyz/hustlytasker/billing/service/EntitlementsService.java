package xyz.hustlytasker.billing.service;

/**
 * Nơi DUY NHẤT trả lời "profile này được làm gì" — đi qua pool (Q-A2-3), áp công tắc tổng, dẫn xuất bằng
 * {@link EntitlementsCalculator}. Mọi gate ở Giai đoạn E (module khác) gọi qua NamedInterface {@code billing::service}
 * và các helper {@code assert*} ở đây, không tự đọc repository của billing.
 */
public interface EntitlementsService {

    Entitlements getEntitlements(String profileId);

    /**
     * D6 / legacy {@code assertWriteAllowed}: ném {@code BILLING_READ_ONLY} (GRACE) hoặc {@code BILLING_LOCKED}
     * khi ĐÃ cưỡng chế; trước mốc cưỡng chế luôn cho qua. Gọi ở đầu MỌI đường ghi chính — legacy có hàm này với
     * 0 nơi gọi, và đó là lý do bảng rule × path tồn tại.
     */
    Entitlements assertWriteAllowed(String profileId);

    /** Gate tính năng theo {@code Plan.features}; ném {@code BILLING_FEATURE_NOT_IN_PLAN} / {@code BILLING_LOCKED}. */
    Entitlements requireFeature(String profileId, String feature);

    /**
     * AF A3 (OPEN_ITEMS N44 (4), D-AF-4, chốt 2026-09-12): LOCKED khoá app phía nhân viên — ném {@code BILLING_LOCKED} khi đã
     * cưỡng chế và profile LOCKED, kể cả đường ĐỌC; GRACE vẫn đọc được. Gọi từ 4 guard truy cập nhân viên ({@code
     * WorkspaceAccessService}, {@code ProfileAccessService}, {@code TaskAccessGuard}, {@code ReviewAccessGuard} qua
     * WorkspaceAccessService) nên có thể chạy nhiều lần một request: kết quả được nhớ theo request (RequestContextHolder), ngoài
     * request (test gọi service thẳng, cron) thì tính mỗi lần. Cổng khách/link /r/ không đi qua các guard này nên không bị.
     */
    void assertStaffAccessAllowed(String profileId);

    /**
     * BG4 (D-BG-5) — cửa sổ giữ "nhật ký & thùng rác" theo gói cho MỌI profile đang có gói hiệu lực (ACTIVE/GRACE — cùng
     * phép dẫn xuất {@link EntitlementsCalculator#derive}, kể cả H24 gói giữ lại), dạng {@code profileId → Plan.retentionDays}.
     * Profile không có trong map = không có gói hiệu lực ⇒ người gọi áp cửa sổ mặc định toàn hệ thống. Dành cho sweep chạy
     * đêm (purge thùng rác review, retention {@code AuditLog}); không phụ thuộc {@code enforcement-start} (cửa sổ là cam kết
     * trên bảng giá, không phải khoá).
     */
    java.util.Map<String, Integer> retentionDaysByProfile();
}
