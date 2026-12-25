package io.quarkusdroneshop.counter.infrastructure;

import io.quarkus.test.junit.QuarkusTestProfile;
import io.smallrye.reactive.messaging.memory.TestingConnector;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 工場連携を有効にし、全チャンネルをメモリに差し替える。 */
public class FactoryTestProfile implements QuarkusTestProfile {

    @Override
    public Map<String, String> getConfigOverrides() {
        Map<String, String> config = new HashMap<>();
        config.put("droneshop.factory.enabled", "true");
        config.put("droneshop.factory.delivery-after", "0s");
        config.put("droneshop.factory.resend-after", "0s");
        for (String in : List.of("orders-in", "orders-up", "production-order-reply", "production-plan",
                "process-progress", "production-result")) {
            config.putAll(TestingConnector.switchIncomingChannelsToTesting(in));
        }
        for (String out : List.of("web-updates", "factory-json", "factory-avro")) {
            config.putAll(TestingConnector.switchOutgoingChannelsToTesting(out));
        }
        return config;
    }
}
