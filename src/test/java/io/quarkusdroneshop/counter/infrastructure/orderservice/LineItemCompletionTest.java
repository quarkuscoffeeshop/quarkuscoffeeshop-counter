package io.quarkusdroneshop.counter.infrastructure.orderservice;

import io.quarkus.test.TestTransaction;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.quarkusdroneshop.counter.domain.*;
import io.quarkusdroneshop.counter.domain.commands.CommandItem;
import io.quarkusdroneshop.counter.domain.commands.PlaceOrderCommand;
import io.quarkusdroneshop.counter.domain.valueobjects.TicketUp;
import io.quarkusdroneshop.infrastructure.OrderService;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 完了の通知は、lineItemId の明細だけを完了にする (順不同の完成と、二重の通知)。 */
@QuarkusTest
@TestProfile(OrderServiceTestProfile.class)
public class LineItemCompletionTest {

    @Inject
    OrderService orderService;

    @Inject
    OrderRepository orderRepository;

    @Test
    @TestTransaction
    public void completesOnlyTheNotifiedLineItemEvenIfRepeated() {
        String orderId = UUID.randomUUID().toString();
        String first = UUID.randomUUID().toString();
        String second = UUID.randomUUID().toString();
        orderService.onOrderInTx(new PlaceOrderCommand(orderId, OrderSource.WEB, Location.TOKYO, null,
                Optional.of(List.of(new CommandItem(first, Item.QDC_A101, "a", BigDecimal.ONE),
                        new CommandItem(second, Item.QDC_A102, "b", BigDecimal.ONE))),
                Optional.empty()));
        TicketUp ticketUp = new TicketUp(orderId, second, Item.QDC_A102, "b", OrderStatus.FULFILLED, "qdca10-factory");

        assertEquals(1, orderService.onOrderUpTx(ticketUp).getOrderUpdates().size());
        assertTrue(orderService.onOrderUpTx(ticketUp).getOrderUpdates().isEmpty());

        OrderRecord order = orderRepository.findById(orderId);
        for (LineItem li : order.getQdca10LineItems()) {
            assertEquals(li.getItemId().equals(second) ? LineItemStatus.FULFILLED : LineItemStatus.IN_PROGRESS,
                    li.getLineItemStatus());
        }
    }
}
