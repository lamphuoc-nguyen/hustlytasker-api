package xyz.hustlytasker.tenant.quota;

/** Xem {@code package-info}. Mọi method: trước {@code app.billing.enforcement-start} luôn cho qua. */
public interface ProfileQuotaPort {

    void assertWriteAllowed(String profileId);

    void assertCanAddSeat(String profileId);

    void requireFeature(String profileId, String feature);

    /**
     * AF N49 (Q-AF-6 = (a), 2026-09-13) — khoá ghi cho đường KHÔI PHỤC profile: GRACE ⇒ chỉ-đọc, LOCKED vì gói hết hạn ⇒ khoá,
     * nhưng LOCKED vì CHƯA TỪNG có gói ⇒ cho qua — profile trong thùng rác không mua gói được (billing đòi profile sống) nên
     * chặn nó là vòng khoá không lối ra.
     */
    void assertWriteAllowedUnlessNeverSubscribed(String profileId);

    /**
     * AF A3 (N44 (4), D-AF-4) — LOCKED khoá app phía nhân viên: ném {@code BILLING_LOCKED} khi đã cưỡng chế và profile LOCKED,
     * kể cả đường ĐỌC. Gọi từ các guard truy cập nhân viên; allowlist dùng biến thể {@code *IgnoringLock} của guard.
     */
    void assertStaffAccessAllowed(String profileId);
}
