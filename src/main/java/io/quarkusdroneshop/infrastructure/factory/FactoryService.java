package io.quarkusdroneshop.infrastructure.factory;

import tools.jackson.databind.ObjectMapper;
import io.quarkusdroneshop.counter.domain.Item;
import io.quarkusdroneshop.counter.domain.LineItem;
import io.quarkusdroneshop.counter.domain.OrderRecord;
import io.quarkusdroneshop.counter.domain.OrderRepository;
import io.quarkusdroneshop.counter.domain.OrderStatus;
import io.quarkusdroneshop.counter.domain.commands.CommandItem;
import io.quarkusdroneshop.counter.domain.commands.PlaceOrderCommand;
import io.quarkusdroneshop.counter.domain.factory.FactoryEvent;
import io.quarkusdroneshop.counter.domain.factory.FactoryLine;
import io.quarkusdroneshop.counter.domain.factory.FactoryOrder;
import io.quarkusdroneshop.counter.domain.factory.FactoryOutbox;
import io.quarkusdroneshop.counter.domain.factory.LineState;
import io.quarkusdroneshop.counter.domain.factory.OrderStage;
import io.quarkusdroneshop.counter.domain.valueobjects.TicketUp;
import io.quarkusdroneshop.infrastructure.OrderService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import org.apache.avro.generic.GenericRecord;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 生産管理との接続と注文追跡。
 * 注文の行をロックしてから更新するので、同じ注文のイベントは順に処理される。
 */
@ApplicationScoped
public class FactoryService {

    private static final Logger LOGGER = LoggerFactory.getLogger(FactoryService.class);
    private static final AtomicLong SEQUENCE = new AtomicLong(System.currentTimeMillis() * 1000);

    @Inject
    ObjectMapper mapper;

    @Inject
    OrderRepository orderRepository;

    @Inject
    OrderService orderService;

    @ConfigProperty(name = "droneshop.factory.resend-after")
    Duration resendAfter;

    @ConfigProperty(name = "droneshop.factory.delivery-after")
    Duration deliveryAfter;

    /** 注文を保存するトランザクションの中で呼ぶ。 */
    @Transactional
    public void onOrderPlaced(PlaceOrderCommand command, OrderRecord saved) {
        List<Map<String, Object>> requestLines = new ArrayList<>();
        List<FactoryLine> lines = new ArrayList<>();
        addLines(command.getId(), command.getQdca10LineItems().orElse(List.of()),
                saved.getQdca10LineItems(), "qdca10", lines, requestLines);
        addLines(command.getId(), command.getQdca10proLineItems().orElse(List.of()),
                saved.getQdca10proLineItems(), "qdca10pro", lines, requestLines);
        if (lines.isEmpty()) {
            return;
        }
        Instant placedAt = saved.getTimestamp();

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("eventId", eventId("cmd-po", command.getId()));
        request.put("orderId", command.getId());
        request.put("requestedAt", placedAt.toEpochMilli());
        request.put("promisedDueAt", command.getPromisedDueAt());
        request.put("deliveryOption", command.getDeliveryOption() == null ? "NORMAL" : command.getDeliveryOption());
        request.put("audience", command.isAudience());
        request.put("lines", requestLines);

        FactoryOrder order = new FactoryOrder();
        order.orderId = command.getId();
        order.requestedAt = placedAt;
        order.requestPayload = json(request);
        order.lastSentAt = Instant.now();
        order.persist();
        lines.forEach(line -> line.persist());

        record(eventId("received", order.orderId), order.orderId, placedAt, "ORDER_RECEIVED", null);
        enqueue("cmd-production-order", order.orderId, "AVRO", order.requestPayload);
        publish(order, lines);
    }

    /** 保存した明細は、注文コマンドと同じ順。ID は保存した側を使う (UUID でない ID は採番し直される)。 */
    private void addLines(String orderId, List<CommandItem> items, List<LineItem> saved, String assemblyLine,
                          List<FactoryLine> lines, List<Map<String, Object>> requestLines) {
        for (int i = 0; i < items.size(); i++) {
            FactoryLine line = new FactoryLine();
            line.lineItemId = saved.get(i).getItemId();
            line.orderId = orderId;
            line.item = items.get(i).item.name();
            line.assemblyLine = assemblyLine;
            lines.add(line);
            requestLines.add(Map.of("lineItemId", line.lineItemId, "item", line.item,
                    "extraSeconds", items.get(i).getExtraSeconds(),
                    "partIds", items.get(i).getPartIds()));
        }
    }

    @Transactional
    public void onReply(GenericRecord reply) {
        String orderId = text(reply, "orderId");
        FactoryOrder order = lock(orderId);
        String result = text(reply, "result");
        if (order == null || !record(text(reply, "eventId"), orderId, Instant.now(), "REQUEST_" + result,
                text(reply, "reason"))) {
            return;
        }
        order.replied = true;
        @SuppressWarnings("unchecked")
        List<Object> rejected = (List<Object>) reply.get("rejectedLineItemIds");
        List<FactoryLine> lines = lines(orderId);
        boolean changed = false;
        for (FactoryLine line : lines) {
            if (rejected.stream().anyMatch(id -> id.toString().equals(line.lineItemId)) && line.onRejected()) {
                cancel(line);
                changed = true;
            }
        }
        if (changed) {
            publish(order, lines);
        }
    }

    @Transactional
    public void onPlan(GenericRecord plan) {
        apply(plan, Instant.now(), "PLAN_" + text(plan, "status"),
                "attempt=" + plan.get("attempt") + " planVersion=" + plan.get("planVersion"),
                (order, line) -> {
                    order.replied = true;
                    String status = text(plan, "status");
                    if ("REJECTED".equals(status) || "CANCELLED".equals(status)) {
                        return false;
                    }
                    return line.onPlan(text(plan, "workOrderId"), (Integer) plan.get("attempt"),
                            Instant.ofEpochMilli((Long) plan.get("plannedEndAt")));
                });
    }

    @Transactional
    public void onProgress(GenericRecord progress) {
        String process = text(progress, "process");
        String phase = text(progress, "phase");
        apply(progress, Instant.ofEpochMilli((Long) progress.get("occurredAt")), process + "_" + phase, null,
                (order, line) -> line.onProgress(text(progress, "workOrderId"), process, phase,
                        (Boolean) progress.get("simulated")));
    }

    @Transactional
    public void onResult(GenericRecord result) {
        boolean good = (Integer) result.get("goodQty") > 0;
        boolean rework = (Boolean) result.get("reworkPlanned");
        apply(result, Instant.ofEpochMilli((Long) result.get("completedAt")),
                good ? "RESULT_GOOD" : "RESULT_DEFECT", text(result, "failureReason"),
                (order, line) -> {
                    if (!line.onResult(text(result, "workOrderId"), good, rework)) {
                        return false;
                    }
                    if (line.state == LineState.COMPLETED) {
                        complete(line);
                    } else if (line.state == LineState.CANCELLED) {
                        cancel(line);
                    }
                    return true;
                });
    }

    private interface LineUpdate {
        boolean apply(FactoryOrder order, FactoryLine line);
    }

    private void apply(GenericRecord event, Instant occurredAt, String type, String detail, LineUpdate update) {
        String orderId = text(event, "orderId");
        String lineItemId = text(event, "lineItemId");
        FactoryOrder order = lock(orderId);
        if (order == null) {
            LOGGER.warn("追跡していない注文のイベントを無視します: orderId={} type={}", orderId, type);
            return;
        }
        if (!record(text(event, "eventId"), orderId, occurredAt, type,
                detail == null ? "lineItemId=" + lineItemId : "lineItemId=" + lineItemId + " " + detail)) {
            return;
        }
        List<FactoryLine> lines = lines(orderId);
        for (FactoryLine line : lines) {
            if (line.lineItemId.equals(lineItemId) && update.apply(order, line)) {
                publish(order, lines);
            }
        }
    }

    /** 応答のない生産指示を、同じ内容で送り直す。 */
    @Transactional
    public void resendUnanswered() {
        Instant before = Instant.now().minus(resendAfter);
        List<FactoryOrder> orders = FactoryOrder.list("replied = false and lastSentAt < ?1", before);
        for (FactoryOrder order : orders) {
            order.lastSentAt = Instant.now();
            enqueue("cmd-production-order", order.orderId, "AVRO", order.requestPayload);
        }
    }

    /** 出荷完了から一定時間が過ぎた注文を、配送完了にする (模擬の配送)。 */
    @Transactional
    public void deliverShipped() {
        List<FactoryOrder> orders = FactoryOrder.list("stage = ?1 and shippedAt <= ?2",
                OrderStage.SHIPPED, Instant.now().minus(deliveryAfter));
        for (FactoryOrder shipped : orders) {
            FactoryOrder order = lock(shipped.orderId);
            order.stage = OrderStage.DELIVERED;
            record(eventId("delivered", order.orderId), order.orderId, Instant.now(), "DELIVERED", null);
            publish(order, lines(order.orderId));
        }
    }

    /** 完了した明細を counter の記録に反映し、order-events の入力 (orders-up) を出す。 */
    private void complete(FactoryLine line) {
        String madeBy = line.assemblyLine + "-factory";
        String name = lineItem(line).getName();
        orderService.onOrderUpTx(new TicketUp(line.orderId, line.lineItemId, Item.valueOf(line.item), name,
                OrderStatus.FULFILLED, madeBy));
        Map<String, Object> up = new LinkedHashMap<>();
        up.put("orderId", line.orderId);
        up.put("lineItemId", line.lineItemId);
        up.put("item", line.item);
        up.put("name", name);
        up.put("timestamp", Instant.now().toEpochMilli());
        up.put("madeBy", madeBy);
        enqueue("orders-up", line.orderId, "JSON", json(up));
    }

    private void cancel(FactoryLine line) {
        orderService.onOrderUpTx(new TicketUp(line.orderId, line.lineItemId, Item.valueOf(line.item), null,
                OrderStatus.CANCELLED, null));
        enqueue("eighty-six", line.orderId, "JSON", json(Map.of(
                "orderId", line.orderId, "lineItemId", line.lineItemId, "item", line.item)));
    }

    /** 段階を決め直して、注文追跡 (データプロダクト) と画面の通知を出す。 */
    private void publish(FactoryOrder order, List<FactoryLine> lines) {
        if (order.stage != OrderStage.DELIVERED) {
            order.stage = OrderStage.of(lines.stream().map(l -> l.state).toList());
        }
        if (order.stage == OrderStage.SHIPPED && order.shippedAt == null) {
            order.shippedAt = Instant.now();
        }
        order.estimatedDueAt = lines.stream()
                .filter(l -> l.state != LineState.CANCELLED && l.plannedEndAt != null)
                .map(l -> l.plannedEndAt)
                .max(Instant::compareTo)
                .orElse(null);
        Long due = order.estimatedDueAt == null ? null : order.estimatedDueAt.toEpochMilli();

        Map<String, Object> tracking = new LinkedHashMap<>();
        tracking.put("orderId", order.orderId);
        tracking.put("stage", order.stage.name());
        tracking.put("estimatedDueAt", due);
        tracking.put("deliveryStatus", deliveryStatus(order.stage));
        tracking.put("lines", lines.stream().map(FactoryService::lineView).toList());
        // eventId は内容から決める (同じ状態の再送は、同じ ID になる)
        tracking.put("eventId", eventId("tracking", json(tracking)));
        enqueue("dataproduct-order-tracking", order.orderId, "AVRO", json(tracking));

        for (FactoryLine line : lines) {
            Map<String, Object> update = new LinkedHashMap<>();
            update.put("orderId", order.orderId);
            update.put("itemId", line.lineItemId);
            update.put("name", lineItem(line).getName());
            update.put("item", line.item);
            update.put("status", line.state == LineState.COMPLETED ? "FULFILLED"
                    : line.state == LineState.CANCELLED ? "CANCELLED" : "IN_PROGRESS");
            update.put("madeBy", line.state == LineState.COMPLETED ? line.assemblyLine + "-factory" : null);
            update.put("stage", order.stage.name());
            update.put("lineState", line.state.name());
            update.put("process", line.process);
            update.put("dueAt", due);
            update.put("promisedDueAt", promisedDueAt(order));
            update.put("simulated", line.simulated);
            enqueue("web-updates", order.orderId, "JSON", json(update));
        }
    }

    /** 受注時に画面で答えた納期。指定のない注文は null。 */
    private Long promisedDueAt(FactoryOrder order) {
        tools.jackson.databind.JsonNode value = mapper.readTree(order.requestPayload).get("promisedDueAt");
        return value == null || value.isNull() ? null : value.asLong();
    }

    static String deliveryStatus(OrderStage stage) {
        return stage == OrderStage.SHIPPED || stage == OrderStage.DELIVERED ? stage.name() : "NONE";
    }

    static Map<String, Object> lineView(FactoryLine line) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("lineItemId", line.lineItemId);
        view.put("state", line.state.name());
        view.put("process", line.process);
        view.put("simulated", line.simulated);
        return view;
    }

    private LineItem lineItem(FactoryLine line) {
        OrderRecord record = orderRepository.findById(line.orderId);
        return record.getLineItems().stream()
                .filter(li -> li.getItemId().equals(line.lineItemId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("明細がありません: " + line.lineItemId));
    }

    private static FactoryOrder lock(String orderId) {
        return FactoryOrder.findById(orderId, LockModeType.PESSIMISTIC_WRITE);
    }

    static List<FactoryLine> lines(String orderId) {
        return FactoryLine.list("orderId = ?1 order by lineItemId", orderId);
    }

    /** 初めての eventId なら記録して true。 */
    private static boolean record(String eventId, String orderId, Instant occurredAt, String type, String detail) {
        if (FactoryEvent.findById(eventId) != null) {
            return false;
        }
        FactoryEvent event = new FactoryEvent();
        event.eventId = eventId;
        event.orderId = orderId;
        event.occurredAt = occurredAt;
        event.type = type;
        event.detail = detail;
        event.persist();
        return true;
    }

    private static void enqueue(String topic, String key, String format, String payload) {
        FactoryOutbox message = new FactoryOutbox();
        message.id = UUID.randomUUID();
        message.seq = SEQUENCE.incrementAndGet();
        message.topic = topic;
        message.msgKey = key;
        message.format = format;
        message.payload = payload;
        message.persist();
    }

    private String json(Object value) {
        return mapper.writeValueAsString(value);
    }

    private static String text(GenericRecord record, String field) {
        Object value = record.get(field);
        return value == null ? null : value.toString();
    }

    static String eventId(String kind, String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((kind + "|" + value).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
