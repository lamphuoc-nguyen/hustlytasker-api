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
}
