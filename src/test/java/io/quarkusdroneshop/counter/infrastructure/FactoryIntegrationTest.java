package io.quarkusdroneshop.counter.infrastructure;

import org.junit.jupiter.api.AfterEach;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkusdroneshop.counter.domain.*;
import io.quarkusdroneshop.counter.domain.commands.CommandItem;
import io.quarkusdroneshop.counter.domain.commands.PlaceOrderCommand;
import io.quarkusdroneshop.counter.domain.factory.FactoryOrder;
import io.quarkusdroneshop.counter.domain.factory.FactoryOutbox;
import io.quarkusdroneshop.counter.domain.factory.OrderStage;
import io.quarkusdroneshop.infrastructure.OrderService;
import io.quarkusdroneshop.infrastructure.PlaceOrderCommandDeserializer;
import io.quarkusdroneshop.infrastructure.factory.FactoryRelay;
import io.quarkusdroneshop.infrastructure.factory.FactoryService;
import io.smallrye.reactive.messaging.kafka.api.OutgoingKafkaRecordMetadata;
import io.smallrye.reactive.messaging.memory.TestOutgoing;
import io.smallrye.reactive.messaging.memory.TestingConnector;
import jakarta.inject.Inject;
import org.eclipse.microprofile.reactive.messaging.spi.Connector;
import org.apache.avro.Schema;
import org.apache.avro.generic.GenericData;
import org.apache.avro.generic.GenericRecord;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestProfile(FactoryTestProfile.class)
public class FactoryIntegrationTest {

    @Inject
    OrderService orderService;

    @Inject
    FactoryService factory;

    @Inject
    FactoryRelay relay;

    @Inject
    @Connector("smallrye-testing")
    TestingConnector connector;

    final String orderId = UUID.randomUUID().toString();
    final String first = UUID.randomUUID().toString();
    final String second = UUID.randomUUID().toString();

    @Test
    void orderIsSentToProductionAndTrackedUntilDelivery() throws IOException {
        TestOutgoing<String> json = connector.sink("factory-json");
        TestOutgoing<GenericRecord> avro = connector.sink("factory-avro");
        json.clear();
        avro.clear();

        place();
        relay.flush();
        GenericRecord command = (GenericRecord) sent(avro, "cmd-production-order").get(0);
        assertEquals(orderId, command.get("orderId").toString());
        assertEquals(2, ((List<?>) command.get("lines")).size());

        // 生産計画 → 進捗 → 実績。2 台目が先に完成する
        factory.onPlan(plan(second, "WO-2", 1));
        factory.onPlan(plan(first, "WO-1", 1));
        assertEquals(OrderStage.SCHEDULED, stage());
        factory.onProgress(progress(second, "WO-2", "SORT", "COMPLETED"));
        assertEquals(OrderStage.IN_PRODUCTION, stage());
        factory.onResult(result(second, "WO-2", 1, false));
        factory.onResult(result(second, "WO-2", 1, false));   // 二重の通知
        assertEquals(LineItemStatus.FULFILLED, status(second));
        assertEquals(LineItemStatus.IN_PROGRESS, status(first));

        // 不良 → 作り直し → 取り下げた指図の古いイベントは無視する
        factory.onResult(result(first, "WO-1", 0, true));
        factory.onProgress(progress(first, "WO-1", "SORT", "COMPLETED"));
        factory.onPlan(plan(first, "WO-3", 2));
        given().get("/api/orders/" + orderId).then().statusCode(200)
                .body("lines.find { it.lineItemId == '" + first + "' }.state", is("PLANNED"));
        factory.onResult(result(first, "WO-3", 1, false));
        assertEquals(OrderStage.SHIPPED, stage());

        factory.deliverShipped();
        assertEquals(OrderStage.DELIVERED, stage());
        relay.flush();

        assertEquals(2, sent(json, "orders-up").size());
        assertTrue(sent(json, "orders-up").stream().allMatch(p -> p.toString().contains("qdca10-factory")));
        assertTrue(sent(json, "eighty-six").isEmpty());
        assertFalse(sent(avro, "dataproduct-order-tracking").isEmpty());
        assertTrue(sent(json, "web-updates").stream().anyMatch(p -> p.toString().contains("\"DELIVERED\"")));
        given().get("/api/orders/" + orderId + "/timeline").then().statusCode(200)
                .body("type", hasItems("ORDER_RECEIVED", "RESULT_DEFECT", "DELIVERED"));
    }

    @Test
    void rejectedLineIsCancelledAndUnansweredRequestIsResent() throws IOException {
        TestOutgoing<String> json = connector.sink("factory-json");
        TestOutgoing<GenericRecord> avro = connector.sink("factory-avro");
        place();
        relay.flush();
        json.clear();
        avro.clear();

        await().until(() -> {
            factory.resendUnanswered();
            relay.flush();
            return !sent(avro, "cmd-production-order").isEmpty();
        });

        GenericData.Record reply = record("cmd-production-order-reply");
        reply.put("eventId", UUID.randomUUID().toString());
        reply.put("orderId", orderId);
        reply.put("result", "REJECTED");
        reply.put("reason", "OUT_OF_STOCK");
        reply.put("rejectedLineItemIds", List.of(first));
        factory.onReply(reply);
        relay.flush();

        assertEquals(LineItemStatus.CANCELLED, status(first));
        assertEquals(LineItemStatus.IN_PROGRESS, status(second));
        assertEquals(1, sent(json, "eighty-six").size());
    }

    /** 受信チャンネルの配線と、web が送る追加項目の読み取り。 */
    @Test
    void messagesArriveThroughTheChannels() throws IOException {
        String body = "{\"id\":\"" + orderId + "\",\"orderSource\":\"WEB\",\"location\":\"TOKYO\","
                + "\"promisedDueAt\":123,\"deliveryOption\":\"EXPRESS\",\"unknown\":1,"
                + "\"qdca10LineItems\":[{\"itemId\":\"" + first + "\",\"item\":\"QDC_A101\",\"name\":\"a\","
                + "\"price\":1,\"extraSeconds\":30}]}";
        PlaceOrderCommand command = new PlaceOrderCommandDeserializer()
                .deserialize("orders-in", body.getBytes(StandardCharsets.UTF_8));
        assertEquals(123L, command.getPromisedDueAt());
        assertEquals(30, command.getQdca10LineItems().orElseThrow().get(0).getExtraSeconds());

        connector.source("orders-in").deliver(command);
        await().until(() -> QuarkusTransaction.requiringNew().call(() -> FactoryOrder.findById(orderId) != null));
        connector.source("production-result").deliver(result(first, "WO-9", 1, false));
        await().until(() -> stage() == OrderStage.SHIPPED);
    }

    private void place() {
        orderService.onOrderInTx(new PlaceOrderCommand(orderId, OrderSource.WEB, Location.TOKYO, null,
                Optional.of(List.of(new CommandItem(first, Item.QDC_A101, "a", BigDecimal.ONE),
                        new CommandItem(second, Item.QDC_A102, "b", BigDecimal.ONE))),
                Optional.empty()));
    }

    private static <T> List<T> sent(TestOutgoing<T> sink, String topic) {
        return sink.sent().stream()
                .filter(m -> m.getMetadata(OutgoingKafkaRecordMetadata.class).orElseThrow().getTopic().equals(topic))
                .map(m -> (T) m.getPayload())
                .toList();
    }

    private OrderStage stage() {
        return QuarkusTransaction.requiringNew().call(() -> FactoryOrder.<FactoryOrder>findById(orderId).stage);
    }

    private LineItemStatus status(String lineItemId) {
        return QuarkusTransaction.requiringNew().call(() ->
                LineItem.<LineItem>findById(UUID.fromString(lineItemId)).getLineItemStatus());
    }

    private static GenericData.Record record(String name) throws IOException {
        return new GenericData.Record(new Schema.Parser().parse(
                Thread.currentThread().getContextClassLoader().getResourceAsStream("avro/" + name + ".avsc")));
    }

    private GenericData.Record event(String schema, String lineItemId, String workOrderId) throws IOException {
        GenericData.Record record = record(schema);
        record.put("eventId", UUID.randomUUID().toString());
        record.put("orderId", orderId);
        record.put("lineItemId", lineItemId);
        record.put("workOrderId", workOrderId);
        return record;
    }

    private GenericData.Record plan(String lineItemId, String workOrderId, int attempt) throws IOException {
        GenericData.Record r = event("dataproduct-production-plan", lineItemId, workOrderId);
        r.put("plannedStartAt", System.currentTimeMillis());
        r.put("plannedEndAt", System.currentTimeMillis() + 60000);
        r.put("planVersion", 1L);
        r.put("attempt", attempt);
        r.put("status", "PLANNED");
        return r;
    }

    private GenericData.Record progress(String lineItemId, String workOrderId, String process, String phase)
            throws IOException {
        GenericData.Record r = event("dataproduct-process-progress", lineItemId, workOrderId);
        r.put("process", process);
        r.put("phase", phase);
        r.put("occurredAt", System.currentTimeMillis());
        r.put("simulated", false);
        return r;
    }

    private GenericData.Record result(String lineItemId, String workOrderId, int good, boolean rework)
            throws IOException {
        GenericData.Record r = event("dataproduct-production-result", lineItemId, workOrderId);
        r.put("goodQty", good);
        r.put("defectQty", 1 - good);
        r.put("completedAt", System.currentTimeMillis());
        r.put("reworkPlanned", rework);
        return r;
    }

    // ---- データ契約の品質条件 (request.md「データ契約」)。どのテストで出たメッセージも、満たすこと ----

    @AfterEach
    void publishedDataMeetsTheContract() {
        relay.flush();
        TestOutgoing<GenericRecord> avro = connector.sink("factory-avro");
        for (GenericRecord r : FactoryIntegrationTest.<GenericRecord>sent(avro, "dataproduct-order-tracking")) {
            assertFalse(r.get("orderId").toString().isBlank(), r.toString());
        }
    }
}
