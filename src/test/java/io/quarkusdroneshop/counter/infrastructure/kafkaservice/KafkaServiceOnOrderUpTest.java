package io.quarkusdroneshop.counter.infrastructure.kafkaservice;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import io.quarkus.test.junit.mockito.InjectSpy;
import io.quarkusdroneshop.counter.domain.commands.PlaceOrderCommand;
import io.quarkusdroneshop.counter.domain.valueobjects.TicketUp;
import io.quarkusdroneshop.counter.infrastructure.OrderServiceMock;
import io.quarkusdroneshop.infrastructure.OrderService;
import io.quarkusdroneshop.counter.domain.TestUtil;
import io.smallrye.reactive.messaging.memory.TestIncoming;
import io.smallrye.reactive.messaging.memory.TestingConnector;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.reactive.messaging.spi.Connector;
import org.junit.jupiter.api.Test;

import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@QuarkusTest @Transactional @TestProfile(KafkaOrderUpProfile.class)
public class KafkaServiceOnOrderUpTest implements QuarkusTestProfile {

    @ConfigProperty(name = "mp.messaging.incoming.orders-up.topic")
    protected String ORDERS_UP;

    @InjectSpy
    OrderService orderService;

    @Inject
    @Connector("smallrye-testing")
    TestingConnector connector;

    /**
     * Verify that the appropriate method is called on OrderService when a TicketUp is received
     * @see TicketUp
     * @see PlaceOrderCommand
     *
     */
    // @Test
    // public void testOrderUp() {

    //     TicketUp orderTicketUp = TestUtil.stubOrderTicketUp();
    //     TestIncoming<TicketUp> ordersUp = connector.source(ORDERS_UP);
    //     ordersUp.send(orderTicketUp);
    //     await().atLeast(2, TimeUnit.SECONDS);
    //     verify(orderService, times(1)).onOrderUp(any(TicketUp.class));
    // }
}
