package xyz.hustlytasker.payroll.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Payroll period round A (KE-HOACH-KY-LUONG §2.4, §4.5 "createTopNBonuses") — the top-bonus algorithm, kept pure so it is
 * unit-tested on its own.
 *
 * <p><b>Ranking.</b> The editors of a Lock's snapshot (at least one TASK item), ordered by their base (sum of TASK items)
 * descending; ties: more tasks first, then {@code userId} ascending — deterministic, never the database's row order (the old
 * algorithm sorted on revenue only, so equal revenues came out in whatever order the GROUP BY returned).
 *
 * <p><b>Tiers.</b> Tier {@code n} (1..10), when enabled, gives the editor ranked {@code n} {@code percent}% of their base. A
 * disabled or missing tier gives nothing and does NOT move the editors below it up (position {@code n} is position
 * {@code n}). A tier beyond the number of ranked editors gives nothing. Amount = base × percent / 100, rounded half-up at the
 * base's scale (unchanged from the old three-tier code).
 */
public final class BonusTierRanking {

    private BonusTierRanking() {
    }

    /** One editor of the snapshot: base in dong and the number of TASK items. */
    public record EditorBase(String userId, BigDecimal baseVnd, int taskCount) {
    }

    /** One tier of the profile ({@code BonusTier}). */
    public record Tier(int rank, boolean enabled, BigDecimal percent) {
    }

    /** A bonus won: tier rank, editor, base it was computed on, percent, amount. */
    public record Award(int rank, String userId, BigDecimal baseVnd, BigDecimal percent, BigDecimal bonusAmount) {
    }

    /** Base desc, task count desc, userId asc. */
    public static final Comparator<EditorBase> ORDER = Comparator
            .comparing((EditorBase e) -> e.baseVnd() != null ? e.baseVnd() : BigDecimal.ZERO, Comparator.reverseOrder())
            .thenComparing(EditorBase::taskCount, Comparator.reverseOrder())
            .thenComparing(EditorBase::userId, Comparator.nullsLast(Comparator.naturalOrder()));

    /** The editors in ranking order (a new list). */
    public static List<EditorBase> rank(Collection<EditorBase> editors) {
        List<EditorBase> ranked = new ArrayList<>(editors);
        ranked.sort(ORDER);
        return ranked;
    }

    /** The bonuses the tiers give to the ranked editors, tier rank ascending. */
    public static List<Award> award(Collection<EditorBase> editors, Collection<Tier> tiers) {
        List<EditorBase> ranked = rank(editors);
        List<Tier> ordered = new ArrayList<>(tiers);
        ordered.sort(Comparator.comparingInt(Tier::rank));
        List<Award> awards = new ArrayList<>();
        for (Tier tier : ordered) {
            if (!tier.enabled() || tier.rank() < 1 || tier.rank() > ranked.size()) {
                continue;
            }
            EditorBase editor = ranked.get(tier.rank() - 1);
            BigDecimal base = editor.baseVnd() != null ? editor.baseVnd() : BigDecimal.ZERO;
            BigDecimal percent = tier.percent() != null ? tier.percent() : BigDecimal.ZERO;
            BigDecimal amount = base.multiply(percent).divide(BigDecimal.valueOf(100), base.scale(), RoundingMode.HALF_UP);
            awards.add(new Award(tier.rank(), editor.userId(), base, percent, amount));
        }
        return awards;
    }
}
