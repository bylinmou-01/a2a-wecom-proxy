package com.example.a2awecom.network;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * Turns on Basic auth for CONNECT tunnels as early as possible: right after the configuration
 * (.env, env vars, YAML) is loaded and before any bean, and so before any java.net.http client,
 * exists. The JDK reads the switch only once per JVM. {@code WecomConfig} repeats the call as a
 * fallback for settings added later (for example by tests).
 * Registered in META-INF/spring.factories.
 */
public class ProxyAuthEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment env, SpringApplication app) {
        String host = env.getProperty("proxy.wecom.proxy-host", "");
        String user = env.getProperty("proxy.wecom.proxy-user", "");
        if (!host.isBlank() && !user.isBlank()) {
            OutboundProxy.enableBasicAuthForProxies();
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE; // after ConfigDataEnvironmentPostProcessor
    }
}
