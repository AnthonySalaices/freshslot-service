# PRD consistency review — 2026-07-10

**Method.** Two independent LLM reviewers, run blind (neither told that any
defect was planted, nor where to look):

- **Reviewer A — cross-PRD consistency:** the five PRDs only; find clauses
  that give conflicting answers to the same concrete question.
- **Reviewer B — spec conformance:** the PRDs against the normative rule set
  (`freshslot/docs/business-rules.md`) and all six decision tables; find PRD
  clauses that demand a different outcome than a decided case.

Findings were adjudicated against the implementation and the decision tables
by the maintainer. Dispositions below.

## Headline

Both reviewers independently ranked the same defect first:

> **PRD 2 R-2e vs PRD 5 R-5d (contradiction, HIGH).** R-2e: "within a
> customer's booking horizon, the cutoff window is the *only* time-based
> restriction… a customer whose tier horizon covers a date may order *any*
> window of that date still ahead of its cutoff." R-5d: "blackout dates are
> never bookable regardless of tier or how the date falls within a booking
> horizon." Concrete divergence: PREMIUM booking Thanksgiving 2026 two days
> ahead, well before cutoff — R-2e demands 201, R-5d (and decision rows
> BLK-002/004/005/008, RSC-004) demand 422 `BLACKOUT_DATE`. Reviewer B
> verified an implementation of R-2e as written would fail four regression
> rows; Reviewer A correctly inferred R-2e (added in PRD 2 rev 1.1) forgot a
> blackout carve-out and that R-5d is the intended rule.

**Disposition: CONFIRMED — deliberately left unfixed.** This clause is the
planted seed for requirements-review demos; the implementation and the suite
follow R-5d. (This file is the annotation; the PRDs themselves stay unmarked.)

## Genuine defects found and fixed

| finding | found by | disposition |
|---|---|---|
| AC-1.3 asserted `blackout: false` for *all* past/beyond-horizon dates, contradicting AC-1.5/R-5d and actual behavior for far-away holiday dates | A + B | **Fixed** — PRD 1 rev 1.1 scopes the flag to non-calendar dates |
| R-4d same-slot no-op vs R-4a "validates under all rules": undecided ordering for a no-op whose slot is now past cutoff / at capacity (every held flash slot is) | A | **Fixed** — PRD 4 rev 1.1: no-op detected before target validation (matches implementation and RSC-008 semantics) |
| R-4a "existence" collided with PRD 3/5's "blackout slots do not exist" (404 vs 422 for a blackout target) | A | **Fixed** — PRD 4 rev 1.1 defines existence as structural id validity |

## Accepted as-is (scoping notes, no text change)

- **R-3e "becomes bookable and listed again"** after capacity frees — scoped
  to the capacity dimension; cutoff (PRD 2) still governs. Reviewer A rated
  minor; the categorical AC-2.7/AC-1.2 already state the winner.
- **PRD 1 Goal "everything it offers must actually be bookable"** — the
  search API is deliberately tier-agnostic and lists to the widest (premium)
  horizon; a STANDARD viewer may see days they cannot yet book. Goal prose,
  not a requirement; AC-1.3/AC-1.6 are the spec.
- **AC-2.8's "if and only if"** — describes the cutoff property test with all
  other booking rules held satisfied; capacity/blackout/horizon rejections are
  specified by their own PRDs.

## Scorecard

- Planted contradiction: **caught, ranked #1, by both reviewers (2/2)**.
- False-positive rate: 0 of 9 findings were wrong about the text; 3 were real
  unplanned defects (now fixed), 3 were accepted scoping notes.
- The two planted *coverage* gaps (AC-4.11, AC-5.10 — see
  `tools/prd_gap_analysis.py`) are invisible to a consistency review by
  design and remain in place.
