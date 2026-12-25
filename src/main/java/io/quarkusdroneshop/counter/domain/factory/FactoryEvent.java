package io.quarkusdroneshop.counter.domain.factory;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** 受け取ったイベントの記録。eventId で重複を除き、時系列表示の元にする。個人名は入れない。 */
@Entity
@Table(name = "factory_event")
public class FactoryEvent extends PanacheEntityBase {

    @Id
    @Column(name = "event_id", length = 128)
    public String eventId;

    @Column(name = "order_id", nullable = false)
    public String orderId;

    @Column(name = "occurred_at", nullable = false)
    public Instant occurredAt;

    @Column(nullable = false)
    public String type;

    @Column(length = 2000)
    public String detail;
}
