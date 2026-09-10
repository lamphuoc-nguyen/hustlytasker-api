package xyz.hustlytasker.tenant.quota;

/** Xem {@code package-info}. Mọi method: trước {@code app.billing.enforcement-start} luôn cho qua. */
public interface ProfileQuotaPort {

    void assertWriteAllowed(String profileId);

    void assertCanAddSeat(String profileId);

    void requireFeature(String profileId, String feature);
}
