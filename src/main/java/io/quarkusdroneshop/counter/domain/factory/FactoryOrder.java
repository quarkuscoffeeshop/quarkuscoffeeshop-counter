package io.quarkusdroneshop.counter.domain.factory;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** 工場に製造を依頼した注文の追跡と、生産指示の再送に使う状態。 */
@Entity
@Table(name = "factory_order")
public class FactoryOrder extends PanacheEntityBase {

    @Id
    @Column(name = "order_id")
    public String orderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    public OrderStage stage = OrderStage.RECEIVED;

    @Column(name = "requested_at", nullable = false)
    public Instant requestedAt;

    @Column(name = "request_payload", nullable = false, length = 8000)
    public String requestPayload;

    @Column(name = "last_sent_at")
    public Instant lastSentAt;

    public boolean replied;

    @Column(name = "shipped_at")
    public Instant shippedAt;

    @Column(name = "estimated_due_at")
    public Instant estimatedDueAt;
}
