package com.example.a2awecom.guard;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.network.OutboundProxy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * REST adapter: POST {@code proxy.guard.http-url} with the request as JSON, expect
 * {@code {"allowed": bool, "redacted_content": string|null, "reason": string}}.
 * The contract is a draft; the real endpoint will be provided later. Only tested against the
 * bundled mock ({@code /mock-permission/check}).
 */
public class HttpPermissionProvider implements PermissionProvider {

    private final ProxyProperties.Guard cfg;
    private final ObjectMapper mapper;
    private final HttpClient http;

    public HttpPermissionProvider(ProxyProperties.Guard cfg, ObjectMapper mapper) {
        this.cfg = cfg;
        this.mapper = mapper;
        this.http = OutboundProxy.configure(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(cfg.getHttpTimeoutSeconds())),
                cfg.getHttpProxy()).build();
    }

    @Override
    public PermissionDecision check(PermissionCheckRequest r) {
        ObjectNode body = mapper.createObjectNode();
        body.put("trace_id", r.traceId());
        body.put("channel", r.channel());
        body.put("user_id", r.userId());
        body.put("session_key", r.sessionKey());
        body.put("chat_type", r.chatType());
        body.put("chat_id", r.chatId());
        body.put("content", r.content());
        body.set("sensitive_tags", mapper.valueToTree(r.sensitiveTags()));
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(cfg.getHttpUrl()))
                    .timeout(Duration.ofSeconds(cfg.getHttpTimeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
            if (cfg.getHttpApiKey() != null && !cfg.getHttpApiKey().isBlank()) {
                b.header(cfg.getHttpApiKeyHeader(), cfg.getHttpApiKey());
            }
            HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() / 100 != 2) {
                throw new PermissionUnavailableException("permission service HTTP " + resp.statusCode(), null);
            }
            JsonNode j = mapper.readTree(resp.body());
            if (!j.has("allowed")) {
                throw new PermissionUnavailableException("permission response has no 'allowed'", null);
            }
            JsonNode red = j.get("redacted_content");
            return new PermissionDecision(j.get("allowed").asBoolean(false),
                    red == null || red.isNull() ? null : red.asText(), j.path("reason").asText(""));
        } catch (PermissionUnavailableException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PermissionUnavailableException("interrupted", e);
        } catch (Exception e) {
            throw new PermissionUnavailableException(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
        }
    }
}
