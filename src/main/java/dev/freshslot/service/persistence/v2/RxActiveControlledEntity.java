package dev.freshslot.service.persistence.v2;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The one-active-controlled-order allowance (PRD 9 R-9d) as a capacity-1
 * conditional counter (TECH-SPEC §4.8): the customer id is the primary key,
 * so acquire is a single-statement MERGE-when-absent (G7) and release a
 * guarded DELETE on the holder (G8). Cross-store by construction — there is
 * no store column. Nothing here can carry an R-9e never-list field.
 */
@Entity
@Table(name = "rx_active_controlled")
public class RxActiveControlledEntity {

    @Id
    @Column(name = "customer_id", length = 64)
    private String customerId;

    /** HOLD | RESERVATION — holds join in a later work package. */
    @Column(name = "holder_kind", nullable = false, length = 12)
    private String holderKind;

    @Column(name = "holder_id", nullable = false, length = 48)
    private String holderId;

    protected RxActiveControlledEntity() {
    }

    public String customerId() {
        return customerId;
    }

    public String holderKind() {
        return holderKind;
    }

    public String holderId() {
        return holderId;
    }
}
