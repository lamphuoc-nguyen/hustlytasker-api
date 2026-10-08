package xyz.hustlytasker.review.service.impl;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BG4 (D-BG-5, D-BG-6) — gom profile theo cửa sổ, sàn = cửa sổ mặc định. Thuần, không Spring. */
class PurgeWindowBucketsTest {

    @Test
    void noSubscribedProfileMeansDefaultOnly() {
        PurgeWindowBuckets b = PurgeWindowBuckets.of(30, Map.of());

        assertTrue(b.isDefaultOnly());
        assertTrue(b.buckets().isEmpty());
        assertEquals(30, b.defaultDays());
    }

    @Test
    void profilesAreGroupedByTheirWindow() {
        PurgeWindowBuckets b = PurgeWindowBuckets.of(30, Map.of("a", 365, "b", 90, "c", 365, "d", 30));

        assertFalse(b.isDefaultOnly());
        assertEquals(Set.of("a", "b", "c", "d"), b.subscribedProfiles());
        Map<Integer, Set<String>> byDays = b.buckets().stream()
                .collect(Collectors.toMap(PurgeWindowBuckets.Bucket::days, x -> Set.copyOf(x.profileIds())));
        assertEquals(Map.of(365, Set.of("a", "c"), 90, Set.of("b"), 30, Set.of("d")), byDays);
    }

    @Test
    void aPlanWindowShorterThanTheDefaultIsRaisedToTheDefault() {
        // D-BG-6: không hàng nào bị xoá sớm hơn hôm nay dù Plan.retentionDays bị seed nhỏ hơn.
        PurgeWindowBuckets b = PurgeWindowBuckets.of(30, Map.of("a", 7));

        assertEquals(List.of(new PurgeWindowBuckets.Bucket(30, List.of("a"))), b.buckets());
    }
}
