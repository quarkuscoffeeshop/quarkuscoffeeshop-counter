package io.quarkusdroneshop.counter.domain.factory;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

/** 送信予定のメッセージ。状態の更新と同じトランザクションで積み、後で送る。 */
@Entity
@Table(name = "factory_outbox")
public class FactoryOutbox extends PanacheEntityBase {

    @Id
    public UUID id;

    public long seq;

    @Column(nullable = false)
    public String topic;

    @Column(name = "msg_key", nullable = false)
    public String msgKey;

    /** JSON または AVRO */
    @Column(nullable = false)
    public String format;

    @Column(nullable = false, length = 8000)
    public String payload;

    public boolean sent;
}
