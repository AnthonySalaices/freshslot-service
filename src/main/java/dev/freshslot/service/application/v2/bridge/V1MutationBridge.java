package dev.freshslot.service.application.v2.bridge;

import dev.freshslot.service.application.v2.HoldSweeper;
import dev.freshslot.service.application.v2.MutationTracker;
import dev.freshslot.service.domain.SlotId;
import dev.freshslot.service.domain.store.Store;
import dev.freshslot.service.domain.store.StoreCatalogV2;
import dev.freshslot.service.domain.store.V2ServiceType;
import dev.freshslot.service.persistence.ReservationEntity;
import dev.freshslot.service.persistence.ReservationRepository;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/**
 * The v1→v2 bridge (TECH-SPEC §10.5): v1 booking mutations move the SAME
 * {@code slot_capacity} ledger v2 DELIVERY/PICKUP windows sell from (R-7i,
 * DR-2), so they must count toward the R-15b snapshot counter and evict the
 * owning store's v2 availability keys (R-16d) — WITHOUT touching a single v1
 * file. A Spring AOP {@code @Around} on the untouched
 * {@code ReservationService.reserve/reschedule/cancel} does it:
 *
 * <ul>
 *   <li>pre-state is captured read-only where the return value cannot carry
 *       it (cancel: was the row CONFIRMED; reschedule: the old slot id);</li>
 *   <li>the join point proceeds UNTOUCHED — no argument mutation, no
 *       exception translation, effects only after a successful return, so v1
 *       wire behavior is bit-identical and the 80-suite cannot observe the
 *       aspect;</li>
 *   <li>effects derive (zip, date, type) → owning store per R-6c; a ZIP no
 *       store serves (v1's virtual ZIPs) is a no-op; otherwise the counter
 *       bump runs in a small follow-up transaction whose post-commit hook
 *       evicts the (store, date, type) availability keys — committed before
 *       the v1 response is written.</li>
 * </ul>
 *
 * <p>{@code @Order(0)} pins the aspect OUTSIDE the {@code @Transactional}
 * advice on v1's {@code cancel}, so the follow-up transaction opens only
 * after the v1 transaction committed — never nested (§5.4). A bridge failure
 * is logged, never propagated: the v1 contract outranks a lost count.
 */
@Aspect
@Component
@Order(0)
public class V1MutationBridge {

    private static final Logger log = LoggerFactory.getLogger(V1MutationBridge.class);

    private final ReservationRepository v1Reservations;
    private final StoreCatalogV2 catalog;
    private final MutationTracker mutations;
    private final HoldSweeper sweeper;
    private final TransactionTemplate bridgeTx;

    public V1MutationBridge(ReservationRepository v1Reservations, StoreCatalogV2 catalog,
                            MutationTracker mutations, HoldSweeper sweeper,
                            PlatformTransactionManager transactionManager) {
        this.v1Reservations = v1Reservations;
        this.catalog = catalog;
        this.mutations = mutations;
        this.sweeper = sweeper;
        this.bridgeTx = new TransactionTemplate(transactionManager);
    }

    @Around("execution(* dev.freshslot.service.application.ReservationService.reserve(..))")
    public Object aroundReserve(ProceedingJoinPoint joinPoint) throws Throwable {
        Object result = joinPoint.proceed();
        if (result instanceof ReservationEntity reservation) {
            effects(Set.of(reservation.slotId()));
        }
        return result;
    }

    @Around("execution(* dev.freshslot.service.application.ReservationService.reschedule(..))")
    public Object aroundReschedule(ProceedingJoinPoint joinPoint) throws Throwable {
        // Read-only peek at the pre-state; the moved row no longer knows its
        // old slot once the call returns.
        String oldSlotId = peek(joinPoint.getArgs())
                .map(ReservationEntity::slotId).orElse(null);
        Object result = joinPoint.proceed();
        if (oldSlotId != null && result instanceof ReservationEntity reservation
                && !oldSlotId.equals(reservation.slotId())) {
            // Both slots moved (a no-op reschedule moved neither). The set
            // dedupes: counts land once per affected (store, date) (R-15b).
            Set<String> slots = new LinkedHashSet<>();
            slots.add(oldSlotId);
            slots.add(reservation.slotId());
            effects(slots);
        }
        return result;
    }

    @Around("execution(* dev.freshslot.service.application.ReservationService.cancel(..))")
    public Object aroundCancel(ProceedingJoinPoint joinPoint) throws Throwable {
        // Only a CONFIRMED→CANCELLED transition frees capacity; repeat
        // cancels of already-CANCELLED rows count nothing (§10.5).
        ReservationEntity pre = peek(joinPoint.getArgs()).orElse(null);
        Object result = joinPoint.proceed();
        if (pre != null && pre.isConfirmed()) {
            effects(Set.of(pre.slotId()));
        }
        return result;
    }

    private Optional<ReservationEntity> peek(Object[] args) {
        if (args.length == 0 || !(args[0] instanceof String reservationId)) {
            return Optional.empty();
        }
        return v1Reservations.findById(reservationId);
    }

    /**
     * Count + evict for every distinct (store, date, type) the touched slots
     * map to. Never throws: v1's answer is already earned and must go out
     * unchanged whatever happens in here.
     */
    private void effects(Set<String> slotIds) {
        try {
            Set<Scope> scopes = new LinkedHashSet<>();
            for (String rawSlotId : slotIds) {
                SlotId slot = SlotId.parse(rawSlotId).orElse(null);
                if (slot == null) {
                    continue;
                }
                V2ServiceType type = V2ServiceType.valueOf(slot.serviceType().name());
                // R-6c ownership: servedZips ∧ capability, lowest id. No
                // owning store (a virtual v1 ZIP) → the mutation is invisible
                // to every v2 surface → no-op.
                Store store = catalog.resolve(slot.zip(), type).orElse(null);
                if (store != null) {
                    scopes.add(new Scope(store.storeId(), slot.date(), type));
                }
            }
            for (Scope scope : scopes) {
                // §8.3: snapshot generation sweeps first — the count below may
                // be the 25th and build a document; lapsed holds must not read
                // as live in it. The sweep opens its own transactions, so it
                // runs BEFORE the follow-up transaction, never inside it.
                sweeper.sweep(scope.storeId(), scope.date());
                bridgeTx.executeWithoutResult(status ->
                        mutations.count(scope.storeId(), scope.date(), scope.type()));
            }
        } catch (RuntimeException bridgeFailure) {
            log.error("v1 mutation bridge effects failed for slots {}", slotIds, bridgeFailure);
        }
    }

    private record Scope(String storeId, LocalDate date, V2ServiceType type) {
    }
}
