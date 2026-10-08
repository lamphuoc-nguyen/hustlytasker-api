package xyz.hustlytasker.review.service.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * BG4 (D-BG-5, D-BG-6) — gom profile theo cửa sổ thùng rác để purge quét <b>theo bucket</b> chứ không lọc trong vòng lặp.
 *
 * <p>Vì sao không lọc trong Java: {@code findPurgeCandidates} trả 200 hàng cũ nhất toàn hệ thống. Nếu 200 hàng đó toàn là
 * hàng Scale còn trong cửa sổ 365 ngày thì hàng Studio quá 30 ngày phía sau <b>không bao giờ tới lượt</b> (BG-4). Cửa sổ
 * phải vào câu truy vấn, và số cửa sổ khác nhau nhỏ (30 / 90 / 365 + mặc định) nên chạy một câu mỗi bucket là rẻ.
 *
 * <p><b>Sàn</b> ({@code defaultDays}): không profile nào có cửa sổ ngắn hơn cửa sổ mặc định toàn hệ thống — không hàng nào
 * bị xoá sớm hơn hôm nay dù {@code Plan.retentionDays} có bị seed nhỏ hơn.
 *
 * @param defaultDays        cửa sổ mặc định (= {@code app.review.purge.trash-retention-days}); cũng là sàn
 * @param buckets            các bucket theo gói (ngày → profile), KHÔNG gồm bucket mặc định
 * @param subscribedProfiles mọi profile có mặt trong một bucket — bucket mặc định là phần bù của tập này
 */
record PurgeWindowBuckets(int defaultDays, List<Bucket> buckets, Set<String> subscribedProfiles) {

    /** Một cửa sổ và các profile dùng nó. */
    record Bucket(int days, List<String> profileIds) {
    }

    static PurgeWindowBuckets of(int defaultDays, Map<String, Integer> retentionDaysByProfile) {
        Map<Integer, List<String>> byDays = new TreeMap<>();
        for (Map.Entry<String, Integer> e : retentionDaysByProfile.entrySet()) {
            int days = Math.max(defaultDays, e.getValue() == null ? defaultDays : e.getValue());
            byDays.computeIfAbsent(days, d -> new ArrayList<>()).add(e.getKey());
        }
        List<Bucket> buckets = new ArrayList<>();
        byDays.forEach((days, profiles) -> buckets.add(new Bucket(days, List.copyOf(profiles))));
        return new PurgeWindowBuckets(defaultDays, List.copyOf(buckets), Set.copyOf(retentionDaysByProfile.keySet()));
    }

    /** {@code true} khi không profile nào có gói ⇒ chỉ có bucket mặc định, và nó phủ toàn hệ thống. */
    boolean isDefaultOnly() {
        return subscribedProfiles.isEmpty();
    }
}
