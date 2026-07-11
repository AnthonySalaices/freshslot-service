package dev.freshslot.service.domain.v2;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;

/**
 * The AUTO_CARE service menu of PRD 11 R-11a: serviceCode → whole-hour
 * duration and appointment price in integer cents. Config-overridable via
 * {@code freshslot.v2.auto-care-menu} (bound by {@link V2PolicyProperties});
 * absent configuration falls back to the shipped R-11a menu. Durations must
 * stay whole hours ≥ 1 — the grid is the contract.
 */
public final class AutoCareMenu {

    /** One menu row. */
    public record Item(int durationHours, int priceCents) {

        public Item {
            if (durationHours < 1) {
                throw new IllegalArgumentException("Menu durations are whole hours >= 1, got: " + durationHours);
            }
        }
    }

    private final Map<String, Item> items;

    public AutoCareMenu(Map<String, Item> items) {
        this.items = new LinkedHashMap<>(items);
    }

    /** Built from the bound configuration seeds, preserving menu order. */
    public static AutoCareMenu fromSeeds(List<V2PolicyProperties.AutoCareServiceSeed> seeds) {
        Map<String, Item> items = new LinkedHashMap<>();
        for (V2PolicyProperties.AutoCareServiceSeed seed : seeds) {
            items.put(seed.code(), new Item(seed.durationHours(), seed.priceCents()));
        }
        return new AutoCareMenu(items);
    }

    /** The R-11a normative menu, used when no configuration overrides it. */
    public static AutoCareMenu shipped() {
        Map<String, Item> items = new LinkedHashMap<>();
        items.put("OIL_CHANGE", new Item(1, 4999));
        items.put("TIRE_ROTATION", new Item(1, 2999));
        items.put("BRAKE_SERVICE", new Item(2, 19999));
        items.put("FULL_DETAIL", new Item(3, 14999));
        return new AutoCareMenu(items);
    }

    public Set<String> codes() {
        return items.keySet();
    }

    public OptionalInt durationHours(String serviceCode) {
        Item item = items.get(serviceCode);
        return item == null ? OptionalInt.empty() : OptionalInt.of(item.durationHours());
    }

    public OptionalInt priceCents(String serviceCode) {
        Item item = items.get(serviceCode);
        return item == null ? OptionalInt.empty() : OptionalInt.of(item.priceCents());
    }
}
