package xyz.hustlytasker.payroll.util;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Payroll period round A — the top-bonus algorithm (plan §2.4): N tiers, deterministic ties, disabled tiers and gaps.
 */
class BonusTierRankingTest {

    private static BonusTierRanking.EditorBase editor(String id, String base, int tasks) {
        return new BonusTierRanking.EditorBase(id, new BigDecimal(base), tasks);
    }

    private static BonusTierRanking.Tier tier(int rank, boolean enabled, String percent) {
        return new BonusTierRanking.Tier(rank, enabled, new BigDecimal(percent));
    }

    @Test
    void tenTiers_eachRankGetsItsOwnPercentOfItsOwnBase() {
        List<BonusTierRanking.EditorBase> editors = IntStream.rangeClosed(1, 12)
                .mapToObj(i -> editor("u" + String.format("%02d", i), String.valueOf(1000 * i), 1))
                .toList();
        List<BonusTierRanking.Tier> tiers = IntStream.rangeClosed(1, 10).mapToObj(r -> tier(r, true, String.valueOf(11 - r))).toList();

        List<BonusTierRanking.Award> awards = BonusTierRanking.award(editors, tiers);

        assertEquals(10, awards.size(), "ten tiers, twelve editors: the ten best are paid, ranks 11-12 get nothing");
        for (int r = 1; r <= 10; r++) {
            BonusTierRanking.Award award = awards.get(r - 1);
            assertEquals(r, award.rank());
            int expectedEditor = 13 - r; // u12 has the largest base
            assertEquals("u" + String.format("%02d", expectedEditor), award.userId());
            BigDecimal expected = BigDecimal.valueOf(1000L * expectedEditor * (11 - r)).divide(BigDecimal.valueOf(100));
            assertEquals(0, expected.compareTo(award.bonusAmount()), "rank " + r);
        }
    }

    @Test
    void ties_moreTasksFirst_thenUserIdAscending_whateverTheInputOrder() {
        List<BonusTierRanking.EditorBase> editors = new ArrayList<>(List.of(
                editor("charlie", "500", 2),
                editor("alice", "500", 3),
                editor("bob", "500", 2),
                editor("dave", "900", 1)));
        List<String> expected = List.of("dave", "alice", "bob", "charlie");

        for (int shuffle = 0; shuffle < 5; shuffle++) {
            Collections.shuffle(editors);
            assertEquals(expected, BonusTierRanking.rank(editors).stream().map(BonusTierRanking.EditorBase::userId).toList());
        }
        List<BonusTierRanking.Award> awards = BonusTierRanking.award(editors,
                List.of(tier(1, true, "10"), tier(2, true, "10"), tier(3, true, "10"), tier(4, true, "10")));
        assertEquals(expected, awards.stream().map(BonusTierRanking.Award::userId).toList());
    }

    @Test
    void disabledTierAndGap_payNothing_andDoNotMoveTheEditorsBelowUp() {
        List<BonusTierRanking.EditorBase> editors = List.of(
                editor("a", "1000", 1), editor("b", "800", 1), editor("c", "600", 1), editor("d", "400", 1), editor("e", "200", 1));
        // Tier 2 disabled, tier 3 absent, tier 4 enabled.
        List<BonusTierRanking.Award> awards = BonusTierRanking.award(editors,
                List.of(tier(4, true, "50"), tier(1, true, "10"), tier(2, false, "99")));

        assertEquals(2, awards.size());
        assertEquals("a", awards.get(0).userId());
        assertEquals(1, awards.get(0).rank());
        assertEquals(0, new BigDecimal("100").compareTo(awards.get(0).bonusAmount()));
        assertEquals("d", awards.get(1).userId(), "rank 4 is the 4th editor even though tiers 2 and 3 pay nothing");
        assertEquals(4, awards.get(1).rank());
        assertEquals(0, new BigDecimal("200").compareTo(awards.get(1).bonusAmount()));
    }

    @Test
    void tiersBeyondTheEditors_orNoTiers_payNothing() {
        List<BonusTierRanking.EditorBase> editors = List.of(editor("solo", "700", 2));
        assertEquals(1, BonusTierRanking.award(editors, List.of(tier(1, true, "10"), tier(2, true, "10"))).size());
        assertTrue(BonusTierRanking.award(editors, List.of()).isEmpty());
        assertTrue(BonusTierRanking.award(List.of(), List.of(tier(1, true, "10"))).isEmpty());
    }

    @Test
    void amount_isRoundedHalfUpAtTheBaseScale() {
        // 505 x 10% = 50.5 -> 51 at scale 0; at the DB scale (30) the exact value is kept.
        BonusTierRanking.Award atScale0 = BonusTierRanking.award(List.of(editor("x", "505", 1)), List.of(tier(1, true, "10"))).get(0);
        assertEquals(new BigDecimal("51"), atScale0.bonusAmount());
        BonusTierRanking.Award atScale2 = BonusTierRanking.award(List.of(editor("x", "505.00", 1)), List.of(tier(1, true, "12.5"))).get(0);
        assertEquals(new BigDecimal("63.13"), atScale2.bonusAmount());
    }
}
