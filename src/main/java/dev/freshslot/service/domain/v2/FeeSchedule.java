package dev.freshslot.service.domain.v2;

import dev.freshslot.service.domain.CustomerTier;
import dev.freshslot.service.domain.store.V2ServiceType;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The PRD 14 fee schedule (R-14a): base cents per service type plus the
 * per-type PREMIUM benefit, which is a structural constant of the PRD —
 * configuration overrides the amounts, never the waive/discount semantics.
 *
 * <ul>
 *   <li>DELIVERY / RX_DELIVERY — waived for PREMIUM ($0.00).</li>
 *   <li>PICKUP — free for everyone (the $0.00 still renders a full block).</li>
 *   <li>DRONE_DELIVERY — PREMIUM pays 50%, rounded HALF_UP to the cent
 *       ($9.99 → exactly $5.00).</li>
 *   <li>ON_DEMAND — base waived for PREMIUM, but surge (R-10e steps by
 *       utilization tier) is NEVER waived and composes additively (R-14b).</li>
 *   <li>AUTO_CARE — the menu price for both tiers: labor is labor. The menu
 *       price arrives from {@link AutoCareMenu} per serviceCode.</li>
 * </ul>
 *
 * <p>All arithmetic is integer cents (DR-12); fees never gate a booking
 * (R-14e) — this class only prices.
 */
public final class FeeSchedule {

    private final Map<V2ServiceType, Integer> baseCents;
    private final List<Integer> surgeStepsCents;

    private FeeSchedule(Map<V2ServiceType, Integer> baseCents, List<Integer> surgeStepsCents) {
        this.baseCents = Map.copyOf(baseCents);
        this.surgeStepsCents = List.copyOf(surgeStepsCents);
    }

    /**
     * Built from the bound configuration ({@code freshslot.v2.fees} +
     * {@code freshslot.v2.surge-steps-cents}); any type or step the
     * environment omits falls back to the shipped R-14a/R-10e numbers.
     */
    public static FeeSchedule fromConfig(Map<String, Integer> configuredCents,
                                         List<Integer> configuredSurgeSteps) {
        FeeSchedule shipped = shipped();
        Map<V2ServiceType, Integer> base = new EnumMap<>(shipped.baseCents);
        configuredCents.forEach((type, cents) ->
                V2ServiceType.parse(type).ifPresent(parsed -> base.put(parsed, cents)));
        List<Integer> steps = configuredSurgeSteps.isEmpty()
                ? shipped.surgeStepsCents : configuredSurgeSteps;
        return new FeeSchedule(base, steps);
    }

    /** The R-14a normative schedule and R-10e surge steps, used when configuration omits them. */
    public static FeeSchedule shipped() {
        return new FeeSchedule(Map.of(
                V2ServiceType.DELIVERY, 499,
                V2ServiceType.PICKUP, 0,
                V2ServiceType.DRONE_DELIVERY, 999,
                V2ServiceType.RX_DELIVERY, 299,
                V2ServiceType.ON_DEMAND, 799),
                List.of(0, 200, 500));
    }

    /**
     * The quote for one (type, tier) at one instant. {@code surgeTierIndex}
     * is the R-10e utilization tier (0/1/2) and applies to ON_DEMAND only —
     * every other type carries surge "0.00" forever (R-14b).
     * {@code menuPriceCents} is the AUTO_CARE menu price and is required for
     * (exactly) that type — an unfiltered AUTO_CARE listing carries no fees
     * block at all (DR-4), so no quote is ever computed without a price.
     */
    public FeeQuote quote(V2ServiceType type, CustomerTier tier, int surgeTierIndex,
                          Integer menuPriceCents) {
        if (type == V2ServiceType.AUTO_CARE) {
            if (menuPriceCents == null) {
                throw new IllegalArgumentException("AUTO_CARE quotes price a serviceCode (R-11a)");
            }
            return FeeQuote.of(menuPriceCents, 0); // none — labor is labor, both tiers
        }
        int base = baseCents.get(type);
        int surge = 0;
        if (type == V2ServiceType.ON_DEMAND) {
            surge = surgeStepsCents.get(Math.min(surgeTierIndex, surgeStepsCents.size() - 1));
            if (tier == CustomerTier.PREMIUM) {
                base = 0; // base waived; the surge above stays — never waived (R-14a)
            }
        } else if (tier == CustomerTier.PREMIUM) {
            base = type == V2ServiceType.DRONE_DELIVERY ? halfUpFiftyPercent(base) : 0;
        }
        return FeeQuote.of(base, surge);
    }

    /** 50% of a cent amount, rounded HALF_UP to the cent — 999 → 500 exactly (AC-14.1). */
    static int halfUpFiftyPercent(int cents) {
        return (cents + 1) / 2;
    }
}
