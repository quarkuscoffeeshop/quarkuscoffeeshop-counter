package io.quarkusdroneshop.infrastructure.factory;

import tools.jackson.databind.ObjectMapper;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkusdroneshop.counter.domain.factory.FactoryOutbox;
import io.smallrye.reactive.messaging.MutinyEmitter;
import io.smallrye.reactive.messaging.kafka.api.OutgoingKafkaRecordMetadata;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;

/**
 * outbox を積んだ順に送る。1 件でも失敗したら止めて、次の呼び出しで同じ所から送り直す。
 * 送信後の記録の前に落ちると同じメッセージが 2 回出るので、受け側は eventId で重複を除く。
 * レプリカは 1 の前提。
 */
@ApplicationScoped
public class FactoryRelay {

    private static final Logger LOGGER = LoggerFactory.getLogger(FactoryRelay.class);

    @Inject
    ObjectMapper mapper;

    @Inject
    @Channel("factory-json")
    MutinyEmitter<String> json;

    @Inject
    @Channel("factory-avro")
    MutinyEmitter<Object> avro;

    @ConfigProperty(name = "droneshop.factory.enabled")
    boolean enabled;

    public synchronized void flush() {
        if (!enabled) {
            return;
        }
        List<FactoryOutbox> pending = QuarkusTransaction.requiringNew()
                .call(() -> FactoryOutbox.list("sent = false order by seq"));
        for (FactoryOutbox message : pending) {
            try {
                send(message);
            } catch (RuntimeException e) {
                LOGGER.error("送信に失敗しました。後で送り直します: topic={} key={}", message.topic, message.msgKey, e);
                return;
            }
            QuarkusTransaction.requiringNew()
                    .run(() -> FactoryOutbox.update("sent = true where id = ?1", message.id));
        }
    }

    private void send(FactoryOutbox message) {
        OutgoingKafkaRecordMetadata<String> metadata = OutgoingKafkaRecordMetadata.<String>builder()
                .withTopic(message.topic)
                .withKey(message.msgKey)
                .build();
        Duration timeout = Duration.ofSeconds(10);
        if ("AVRO".equals(message.format)) {
            Object record = AvroJson.convert(AvroJson.schema(message.topic), mapper.readTree(message.payload));
            avro.sendMessage(Message.of(record).addMetadata(metadata)).await().atMost(timeout);
        } else {
            json.sendMessage(Message.of(message.payload).addMetadata(metadata)).await().atMost(timeout);
        }
    }
}
