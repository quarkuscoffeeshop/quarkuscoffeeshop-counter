package io.quarkusdroneshop.counter.infrastructure;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.h2.H2DatabaseTestResource;
import io.smallrye.reactive.messaging.memory.TestingConnector;

import java.util.HashMap;
import java.util.Map;

public class KafkaH2TestResource extends H2DatabaseTestResource {


    @Override
    public Map<String, String> start() {
        super.start();
        Map<String, String> env = new HashMap<>();
        Map<String, String> props1 = TestingConnector.switchIncomingChannelsToTesting("orders-in");
        Map<String, String> props2 = TestingConnector.switchIncomingChannelsToTesting("orders-up");
        Map<String, String> props3 = TestingConnector.switchOutgoingChannelsToTesting("qdca10");
        Map<String, String> props4 = TestingConnector.switchOutgoingChannelsToTesting("qdca10pro");
        Map<String, String> props5 = TestingConnector.switchOutgoingChannelsToTesting("web-updates");
        env.putAll(props1);
        env.putAll(props2);
        env.putAll(props3);
        env.putAll(props4);
        env.putAll(props5);
        return env;
    }

    @Override
    public void stop() {
        TestingConnector.clear();
    }
}
