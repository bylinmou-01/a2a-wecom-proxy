package com.example.a2awecom.a2a;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import com.example.a2awecom.config.ProxyProperties;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Fetches the Agent Card once at startup and logs what the proxy will use (name, protocol
 * version, streaming, JSON-RPC URL). Not fatal: if the card cannot be read the proxy still
 * starts and retries on the first message.
 */
@Component
@Order(0)
public class AgentCardDiscovery implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AgentCardDiscovery.class);

    private final A2aAgentClient client;
    private final ProxyProperties props;

    public AgentCardDiscovery(A2aAgentClient client, ProxyProperties props) {
        this.client = client;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (props.getA2a().getAgentCardUrl().isBlank()) {
            log.info("A2A_AGENT_CARD_URL not set; skipping agent card discovery");
            return;
        }
        try {
            JsonNode card = client.fetchCard();
            log.info("A2A agent card: name='{}' protocolVersion={} transport={} streaming={} url set={}",
                    card.path("name").asText(), card.path("protocolVersion").asText(),
                    card.path("preferredTransport").asText(), card.path("capabilities").path("streaming").asBoolean(),
                    card.hasNonNull("url"));
        } catch (Exception e) {
            log.warn("could not read the A2A agent card at startup ({}); will retry on first message", e.getMessage());
        }
    }
}
