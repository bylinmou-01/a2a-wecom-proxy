package com.example.a2awecom.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import com.example.a2awecom.a2a.A2aAgentClient;
import com.example.a2awecom.a2a.JsonRpcA2aAgentClient;
import com.example.a2awecom.session.InMemorySessionStore;
import com.example.a2awecom.session.JdbcSessionStore;
import com.example.a2awecom.session.SessionStore;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Wiring for the channel-independent parts: A2A client and session store. */
@Configuration
public class ProxyConfig {

    @Bean
    public A2aAgentClient a2aAgentClient(ProxyProperties props, ObjectMapper mapper) {
        return new JsonRpcA2aAgentClient(props.getA2a(), mapper);
    }

    @Bean
    public SessionStore sessionStore(ProxyProperties props, JdbcTemplate jdbc) {
        double ttl = props.getSession().getTtlHours();
        if ("memory".equalsIgnoreCase(props.getSession().getStore())) {
            return new InMemorySessionStore(ttl);
        }
        return new JdbcSessionStore(jdbc, ttl);
    }
}
