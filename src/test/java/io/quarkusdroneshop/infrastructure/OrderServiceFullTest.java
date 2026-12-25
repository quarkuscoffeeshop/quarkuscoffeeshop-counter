package io.quarkusdroneshop.infrastructure;

import io.quarkus.test.TestTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkusdroneshop.counter.domain.*;
import io.quarkusdroneshop.counter.domain.commands.PlaceOrderCommand;
import io.quarkusdroneshop.counter.domain.valueobjects.OrderEventResult;
import io.quarkusdroneshop.counter.domain.valueobjects.TicketUp;
import io.quarkusdroneshop.counter.domain.valueobjects.OrderUpdate;
import io.smallrye.reactive.messaging.memory.TestOutgoing;
import io.smallrye.reactive.messaging.memory.TestingConnector;
import org.eclipse.microprofile.reactive.messaging.spi.Connector;
import org.junit.jupiter.api.Test;

import jakarta.inject.Inject;
import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestProfile(InfrastructureTestProfile.class)
public class OrderServiceFullTest {

    @Inject
    OrderService orderService;

    @Inject
    OrderRepository orderRepository;

    @Inject
    @Connector("smallrye-testing")
    TestingConnector connector;

    @Test
    @TestTransaction
    public void testOnOrderInTxWithQdca10() {
        PlaceOrderCommand cmd = TestUtil.stubPlaceOrderCommand();
        OrderEventResult result = orderService.onOrderInTx(cmd);

        assertNotNull(result);
        assertNotNull(result.getOrder());
        assertNotNull(result.getOrderUpdates());
    }

    @Test
    @TestTransaction
    public void testOnOrderInTxWithQdca10pro() {
        PlaceOrderCommand cmd = TestUtil.stubPlaceOrderCommandSingleQDCA10Pro();
        OrderEventResult result = orderService.onOrderInTx(cmd);

        assertNotNull(result);
        assertNotNull(result.getOrder());
    }

    @Test
    @TestTransaction
    public void testOnOrderInTxWithBoth() {
        PlaceOrderCommand cmd = TestUtil.stubPlaceOrderCommandQDCA10AndQDCA10Pro();
        OrderEventResult result = orderService.onOrderInTx(cmd);

        assertNotNull(result);
        assertTrue(result.getOrder().getQdca10LineItems().isPresent());
        assertTrue(result.getOrder().getQdca10proLineItems().isPresent());
    }

    @Test
    @TestTransaction
    public void testOnOrderInTxWithLoyaltyMember() {
        PlaceOrderCommand cmd = TestUtil.stubPlaceOrderCommand();
        OrderEventResult result = orderService.onOrderInTx(cmd);

        assertNotNull(result.getOutboxEvents());
        // OrderCreatedEvent + LoyaltyMemberPurchaseEvent
        assertEquals(2, result.getOutboxEvents().size());
    }

    @Test
    @TestTransaction
    public void testOnOrderUpTxOrderNotFound() {
        // dataproduct-order-events はパーティション順序が保証されないため、
        // 対象注文がまだ永続化されていない場合は例外を投げ、呼び出し元でリトライさせる
        // (KafkaService#orderUp 参照)。
        TicketUp ticketUp = new TicketUp(
            UUID.randomUUID().toString(), UUID.randomUUID().toString(), Item.QDC_A101, "Taro", OrderStatus.FULFILLED, "Worker"
        );

        assertThrows(OrderNotFoundException.class, () -> orderService.onOrderUpTx(ticketUp));
    }

    @Test
    @TestTransaction
    public void testOnOrderUpTxOrderFound() {
        // 1. Place order
        PlaceOrderCommand cmd = TestUtil.stubPlaceOrderCommand();
        OrderEventResult placed = orderService.onOrderInTx(cmd);
        Order order = placed.getOrder();
        String orderId = order.getOrderId();

        // 2. Get the lineItem
        LineItem lineItem = order.getQdca10LineItems().get().get(0);

        // 3. Send TicketUp
        TicketUp ticketUp = new TicketUp(
            orderId,
            lineItem.getItemId(),
            lineItem.getItem(),
            lineItem.getName(),
            OrderStatus.FULFILLED,
            "Worker"
        );

        OrderEventResult result = orderService.onOrderUpTx(ticketUp);
        assertNotNull(result);
        assertFalse(result.getOrderUpdates().isEmpty());
        assertEquals(LineItemStatus.FULFILLED, result.getOrderUpdates().get(0).getStatus());
    }

    @Test
    @TestTransaction
    public void testOnOrderUpTxAllFulfilled() {
        // Place and then fulfill
        PlaceOrderCommand cmd = TestUtil.stubPlaceOrderCommand();
        OrderEventResult placed = orderService.onOrderInTx(cmd);
        String orderId = placed.getOrder().getOrderId();
        LineItem lineItem = placed.getOrder().getQdca10LineItems().get().get(0);

        TicketUp ticketUp = new TicketUp(
            orderId, lineItem.getItemId(),
            lineItem.getItem(), lineItem.getName(), OrderStatus.FULFILLED, "Worker"
        );
        orderService.onOrderUpTx(ticketUp);

        // Fulfill again (should produce 0 updates)
        OrderEventResult secondResult = orderService.onOrderUpTx(ticketUp);
        assertNotNull(secondResult);
        assertEquals(0, secondResult.getOrderUpdates().size());
    }

    @Test
    @TestTransaction
    public void testOnOrderUpTxWithQdca10proOrder() {
        // Place order with both qdca10 and qdca10pro
        PlaceOrderCommand cmd = TestUtil.stubPlaceOrderCommandQDCA10AndQDCA10Pro();
        OrderEventResult placed = orderService.onOrderInTx(cmd);
        Order order = placed.getOrder();
        String orderId = order.getOrderId();

        // Fulfill the qdca10pro item
        LineItem proItem = order.getQdca10proLineItems().get().get(0);
        TicketUp ticketUp = new TicketUp(
            orderId,
            proItem.getItemId(),
            proItem.getItem(),
            proItem.getName(),
            OrderStatus.FULFILLED,
            "Worker"
        );

        OrderEventResult result = orderService.onOrderUpTx(ticketUp);
        assertNotNull(result);
        assertFalse(result.getOrderUpdates().isEmpty());
    }

    @Test
    public void testSendOrderUpdate() {
        TestOutgoing<Object> sink = connector.sink("web-updates");
        OrderUpdate update = new OrderUpdate("o1", "i1", "Taro", Item.QDC_A101, LineItemStatus.FULFILLED, "Worker");
        assertDoesNotThrow(() -> orderService.sendOrderUpdate(update));
    }

    @Test
    public void testToString() {
        String str = orderService.toString();
        assertNotNull(str);
        assertTrue(str.contains("OrderService"));
    }
}
