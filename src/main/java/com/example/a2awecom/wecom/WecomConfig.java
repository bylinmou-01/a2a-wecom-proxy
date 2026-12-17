package com.example.a2awecom.wecom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Configuration;

import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.ha.IdempotencyStore;
import com.example.a2awecom.ha.LeaderElector;
import com.example.a2awecom.network.OutboundProxy;
import com.example.a2awecom.reply.ReplyPipeline;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * Wires the WeCom side only when proxy.wecom.enabled=true (WECOM_ENABLED=true). With it off,
 * the app runs in local test mode: the HTTP endpoints and runners call ReplyPipeline directly
 * and no WeCom connection is made.
 */
@Configuration
@ConditionalOnProperty(prefix = "proxy.wecom", name = "enabled", havingValue = "true")
public class WecomConfig implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(WecomConfig.class);

    private final MessageDispatcher dispatcher;
    private final WecomWsClient client;
    private volatile boolean running;

    public WecomConfig(ProxyProperties props, ObjectMapper mapper, ReplyPipeline pipeline,
                       IdempotencyStore idempotency, LeaderElector leader, MeterRegistry meters) {
        ProxyProperties.Wecom w = props.getWecom();
        if (!w.getProxyHost().isBlank() && !w.getProxyUser().isBlank()) {
            // before any java.net.http client exists: the JDK reads these properties only once
            OutboundProxy.enableBasicAuthForProxies();
        }
        this.dispatcher = new MessageDispatcher(props.getWecom(), mapper, pipeline, idempotency, meters);
        this.client = new WecomWsClient(props.getWecom(), props.getHa(), leader, mapper, dispatcher::onFrame);
        this.dispatcher.attach(client);
    }

    public WecomWsClient client() {
        return client;
    }

    @Override
    public void start() {
        log.info("starting WeCom long connection");
        client.start();
        running = true;
    }

    @Override
    public void stop() {
        client.stop();
        dispatcher.shutdown();
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }
}
