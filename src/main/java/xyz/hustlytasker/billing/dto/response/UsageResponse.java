package xyz.hustlytasker.billing.dto.response;

/** "Đã dùng bao nhiêu" cạnh trần — {@code null} trần = không giới hạn. Cho banner/màn Gói cước. */
public record UsageResponse(
        long seatsUsed,
        Integer seatLimit,
        long storageUsedBytes,
        Long storageLimitBytes,
        long invoicesThisMonth,
        Integer invoicesPerMonth,
        long portalClients,
        Integer portalClientsLimit,
        long poolProfiles,
        Integer profilesIncluded,
        boolean enforced
) {
}
