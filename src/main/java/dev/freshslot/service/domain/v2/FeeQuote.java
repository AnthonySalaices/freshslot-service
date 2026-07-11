package dev.freshslot.service.domain.v2;

/**
 * One computed fee (PRD 14): base + surge = total, held as integer cents from
 * computation to storage. Rendering to the wire is DR-12's fixed two-decimal
 * string ({@code cents/100} formatted {@code #.00}) so the JSON bytes can
 * never drift with a mapper setting — the same philosophy as the v1 timestamp
 * strings. No floating point exists anywhere in the fee path.
 */
public record FeeQuote(int baseFeeCents, int surgeFeeCents, int totalFeeCents) {

    public static FeeQuote of(int baseFeeCents, int surgeFeeCents) {
        return new FeeQuote(baseFeeCents, surgeFeeCents, baseFeeCents + surgeFeeCents);
    }

    /** DR-12: integer cents to the exactly-two-decimal wire string ("799" → "7.99", "0" → "0.00"). */
    public static String render(int cents) {
        return "%d.%02d".formatted(cents / 100, cents % 100);
    }
}
