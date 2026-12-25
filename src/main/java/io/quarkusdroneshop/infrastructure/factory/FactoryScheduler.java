package io.quarkusdroneshop.infrastructure.factory;

import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** 再送、配送完了、送り残しの outbox。 */
@ApplicationScoped
public class FactoryScheduler {

    @Inject
    FactoryService service;

    @Inject
    FactoryRelay relay;

    @ConfigProperty(name = "droneshop.factory.enabled")
    boolean enabled;

    @Scheduled(every = "1s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void tick() {
        if (enabled) {
            service.resendUnanswered();
            service.deliverShipped();
            relay.flush();
        }
    }
}
