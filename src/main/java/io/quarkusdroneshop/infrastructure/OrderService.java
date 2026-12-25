package io.quarkusdroneshop.infrastructure;

import io.debezium.outbox.quarkus.ExportedEvent;
import io.quarkusdroneshop.counter.domain.LineItem;
import io.quarkusdroneshop.counter.domain.LineItemStatus;
import io.quarkusdroneshop.counter.domain.Order;
import io.quarkusdroneshop.counter.domain.OrderRepository;
import io.quarkusdroneshop.counter.domain.OrderStatus;
import io.quarkusdroneshop.counter.domain.OrderRecord;
import io.quarkusdroneshop.counter.domain.commands.PlaceOrderCommand;
import io.quarkusdroneshop.counter.domain.valueobjects.DashboardUpdate;
import io.quarkusdroneshop.counter.domain.valueobjects.OrderEventResult;
import io.quarkusdroneshop.counter.domain.valueobjects.OrderUpdate;
import io.quarkusdroneshop.counter.domain.valueobjects.TicketUp;
import org.eclipse.microprofile.context.ThreadContext;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.List;
import io.quarkusdroneshop.infrastructure.factory.FactoryService;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.util.ArrayList;

@ApplicationScoped
public class OrderService {

    final Logger logger = LoggerFactory.getLogger(OrderService.class);

    @Inject
    ThreadContext threadContext;

    @Inject
    FactoryService factoryService;

    @ConfigProperty(name = "droneshop.factory.enabled", defaultValue = "false")
    boolean factoryEnabled;

    @Inject
    OrderRepository orderRepository;

    @Inject
    Event<ExportedEvent<?, ?>> event;

    @Channel("web-updates")
    Emitter<DashboardUpdate> dashboardUpdateEmitter;

    @Transactional
    public OrderEventResult onOrderInTx(final PlaceOrderCommand placeOrderCommand) {
        logger.debug("onOrderInTx: {}", placeOrderCommand);

        OrderEventResult result = Order.createFromCommand(placeOrderCommand);
        Order order = result.getOrder();

        OrderRecord orderRecord = new OrderRecord();
        orderRecord.setOrderId(order.getOrderId());
        orderRecord.setOrderSource(order.getOrderSource());
        orderRecord.setLoyaltyMemberId(order.getLoyaltyMemberId().orElse(null));
        orderRecord.setTimestamp(order.getTimestamp());
        orderRecord.setOrderStatus(OrderStatus.PLACED);
        orderRecord.setLocation(order.getLocation());

        if (order.getQdca10LineItems().isPresent()) {
            List<LineItem> lineItems = order.getQdca10LineItems().get();
            for (LineItem item : lineItems) {
                item.setOrder(orderRecord);
            }
            orderRecord.setQdca10LineItems(lineItems);
        }

        if (order.getQdca10proLineItems().isPresent()) {
            List<LineItem> lineItems = order.getQdca10proLineItems().get();
            for (LineItem item : lineItems) {
                item.setOrder(orderRecord);
            }
            orderRecord.setQdca10proLineItems(lineItems);
        }

        orderRepository.persist(orderRecord);

        if (factoryEnabled) {
            // 生産指示は、注文の保存と同じトランザクションで outbox に積む
            factoryService.onOrderPlaced(placeOrderCommand, orderRecord);
        }

        result.getOutboxEvents().forEach(exportedEvent -> {
            logger.debug("Firing event: {}", exportedEvent);
            event.fire(exportedEvent);
        });

        // Homeoffice への注文通知は dataproduct-order-events (order-events Flink ジョブが
        // orders-in を取り込んで発行する ORDER_PLACED) 経由に統一されている。
        // Homeoffice 側で orderId 単位に明細を集約して受信する。

        return result;
    }

    @Transactional
    public OrderEventResult onOrderUpTx(TicketUp ticketUp) {
        logger.debug("Handling TicketUp: {}", ticketUp);
    
        // 該当注文を取得
        OrderRecord orderRecord = orderRepository.findById(ticketUp.getOrderId().toString());
        if (orderRecord == null) {
            // dataproduct-order-events はパーティション順序が保証されないため、
            // ORDER_PLACED より先にこのイベントが届くことがある。呼び出し元でリトライさせる。
            throw new OrderNotFoundException(ticketUp.getOrderId().toString());
        }
    
        // ドメイン変換（将来の拡張のため）
        Order order = Order.fromOrderRecord(orderRecord);

        // 更新する LineItem を収集（再送防止）
        List<OrderUpdate> updates = new ArrayList<>();
        List<LineItem> allLineItems = new ArrayList<>();

        if (orderRecord.getQdca10LineItems() != null) {
            allLineItems.addAll(orderRecord.getQdca10LineItems());
        }
        if (orderRecord.getQdca10proLineItems() != null) {
            allLineItems.addAll(orderRecord.getQdca10proLineItems());
        }

        // 完了も欠品のキャンセルも、通知の lineItemId の明細だけを更新する。
        // 順不同に完成したり、同じ通知が 2 回届いたりしても、他の明細は変えない。
        LineItemStatus newStatus = ticketUp.getStatus() == OrderStatus.CANCELLED
                ? LineItemStatus.CANCELLED
                : LineItemStatus.FULFILLED;
        for (LineItem li : allLineItems) {
            if (ticketUp.getLineItemId() == null || !ticketUp.getLineItemId().equals(li.getItemId())) {
                continue;
            }
            if (li.getLineItemStatus() != LineItemStatus.CANCELLED
                    && li.getLineItemStatus() != LineItemStatus.FULFILLED) {
                li.setLineItemStatus(newStatus);
                updates.add(new OrderUpdate(
                    orderRecord.getOrderId(),
                    li.getItemId(),
                    li.getName(),
                    li.getItem(),
                    newStatus,
                    ticketUp.getMadeBy()
                ));
            }
            break;
        }

        // Order 状態も更新（変更があったときのみ）
        if (!updates.isEmpty()) {
            boolean allTerminal = allLineItems.stream().allMatch(li ->
                li.getLineItemStatus() == LineItemStatus.FULFILLED
                        || li.getLineItemStatus() == LineItemStatus.CANCELLED);
            boolean anyCancelled = allLineItems.stream()
                    .anyMatch(li -> li.getLineItemStatus() == LineItemStatus.CANCELLED);
            if (allTerminal) {
                orderRecord.setOrderStatus(anyCancelled ? OrderStatus.CANCELLED : OrderStatus.FULFILLED);
            }
            orderRepository.persist(orderRecord);
            logger.debug("Order and {} LineItems updated and persisted", updates.size());
        } else {
            logger.debug("No updates required (all LineItems already in a terminal state)");
        }

        return new OrderEventResult(updates);
    }

    public void sendOrderUpdate(OrderUpdate update) {
        logger.debug("Sending DashboardUpdate: {}", update);

        DashboardUpdate dashboardUpdate = new DashboardUpdate(
            update.getOrderId(),
            update.getItemId(),
            update.getName(),
            update.getItem(),
            update.getStatus(),
            update.getMadeBy().orElse(null)
        );
        dashboardUpdateEmitter.send(dashboardUpdate);
    }

    @Override
    public String toString() {
        return "OrderService{"
                + "threadContext=" + threadContext
                + ", orderRepository=" + orderRepository
                + ", event=" + event
                + ", orderUpdateEmitter=" + dashboardUpdateEmitter
                + '}';
    }
}
