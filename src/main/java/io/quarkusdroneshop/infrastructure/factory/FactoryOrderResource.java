package io.quarkusdroneshop.infrastructure.factory;

import io.quarkusdroneshop.counter.domain.factory.FactoryEvent;
import io.quarkusdroneshop.counter.domain.factory.FactoryOrder;
import jakarta.transaction.Transactional;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 注文の現在の状態と時系列。個人名は返さない。 */
@Path("/api/orders/{orderId}")
@Produces(MediaType.APPLICATION_JSON)
public class FactoryOrderResource {

    @ConfigProperty(name = "droneshop.factory.enabled")
    boolean enabled;

    @GET
    @Transactional
    public Map<String, Object> current(@PathParam("orderId") String orderId) {
        FactoryOrder order = find(orderId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("orderId", order.orderId);
        body.put("stage", order.stage.name());
        body.put("estimatedDueAt", order.estimatedDueAt == null ? null : order.estimatedDueAt.toEpochMilli());
        body.put("deliveryStatus", FactoryService.deliveryStatus(order.stage));
        body.put("lines", FactoryService.lines(orderId).stream().map(FactoryService::lineView).toList());
        return body;
    }

    @GET
    @Path("/timeline")
    @Transactional
    public List<Map<String, Object>> timeline(@PathParam("orderId") String orderId) {
        find(orderId);
        List<FactoryEvent> events = FactoryEvent.list("orderId = ?1 order by occurredAt", orderId);
        return events.stream().map(event -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("occurredAt", event.occurredAt.toEpochMilli());
            row.put("type", event.type);
            row.put("detail", event.detail);
            return row;
        }).toList();
    }

    private FactoryOrder find(String orderId) {
        FactoryOrder order = enabled ? FactoryOrder.findById(orderId) : null;
        if (order == null) {
            throw new NotFoundException();
        }
        return order;
    }
}
