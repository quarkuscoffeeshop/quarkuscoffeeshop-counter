package io.quarkusdroneshop.counter.infrastructure;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.smallrye.reactive.messaging.memory.TestingConnector;

import java.util.HashMap;
import java.util.Map;

/**
 * Switches Kafka Topics to in-memory channels for testing
 */
public class KafkaTestResource implements QuarkusTestResourceLifecycleManager {

    @Override
    public Map<String, String> start() {
        Map<String, String> env = new HashMap<>();
        Map<String, String> props1 = TestingConnector.switchIncomingChannelsToTesting("orders-in");
        Map<String, String> props2 = TestingConnector.switchIncomingChannelsToTesting("orders-up");
        Map<String, String> props3 = TestingConnector.switchOutgoingChannelsToTesting("qdca10");
        Map<String, String> props4 = TestingConnector.switchOutgoingChannelsToTesting("qdca10pro");
        Map<String, String> props5 = TestingConnector.switchOutgoingChannelsToTesting("web-updates");
        Map<String, String> props6 = TestingConnector.switchOutgoingChannelsToTesting("homeoffice-orders-in");
        env.putAll(props1);
        env.putAll(props2);
        env.putAll(props3);
        env.putAll(props4);
        env.putAll(props5);
        env.putAll(props6);
        return env;
    }

    @Override
    public void stop() {

        TestingConnector.clear();
    }
}
