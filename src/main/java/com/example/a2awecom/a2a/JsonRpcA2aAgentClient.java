package com.example.a2awecom.a2a;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.a2awecom.config.ProxyProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A2A (protocol v0.3.0) JSON-RPC client over HTTP, with SSE streaming, built on
 * java.net.http.HttpClient. No SDK on purpose: the wire format stays visible while HiAgent's
 * behaviour (contextId handling, how text is streamed) is still unknown.
 *
 * <p>Settings are read from {@link ProxyProperties} on every call.
 */
public class JsonRpcA2aAgentClient implements A2aAgentClient {

    private static final Logger log = LoggerFactory.getLogger(JsonRpcA2aAgentClient.class);

    private final ProxyProperties.A2a props;
    private final ObjectMapper mapper;
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "a2a-timeout");
        t.setDaemon(true);
        return t;
    });

    private volatile HttpClient http;
    private volatile String cachedCardUrl;
    private volatile JsonNode cachedCard;

    public JsonRpcA2aAgentClient(ProxyProperties.A2a props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    private HttpClient http() {
        if (http == null) {
            synchronized (this) {
                if (http == null) {
                    HttpClient.Builder b = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(props.getConnectTimeoutSeconds()))
                            .followRedirects(HttpClient.Redirect.NORMAL);
                    if (props.getHttpProxy() != null && !props.getHttpProxy().isBlank()) {
                        String[] hp = props.getHttpProxy().split(":");
                        b.proxy(ProxySelector.of(new InetSocketAddress(hp[0], Integer.parseInt(hp[1]))));
                    }
                    http = b.build();
                }
            }
        }
        return http;
    }

    private HttpRequest.Builder request(String url, String accept) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url))
                .header("Accept", accept)
                .header("Content-Type", "application/json");
        if (props.getApiKey() != null && !props.getApiKey().isBlank()) {
            b.header(props.getApiKeyHeader(), props.getApiKey());
        }
        for (Map.Entry<String, String> h : props.getExtraHeaders().entrySet()) {
            b.header(h.getKey(), h.getValue());
        }
        return b;
    }

    // ------------------------------------------------------------------ card

    @Override
    public JsonNode fetchCard() {
        String url = props.getAgentCardUrl();
        if (url == null || url.isBlank()) {
            throw new A2aException("proxy.a2a.agent-card-url (A2A_AGENT_CARD_URL) is not set");
        }
        if (url.equals(cachedCardUrl) && cachedCard != null) {
            return cachedCard;
        }
        try {
            HttpResponse<String> resp = http().send(
                    request(url, "application/json").GET().timeout(Duration.ofSeconds(30)).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                throw new A2aException("agent card HTTP " + resp.statusCode() + ": " + abbreviate(resp.body()));
            }
            JsonNode card = mapper.readTree(resp.body());
            cachedCardUrl = url;
            cachedCard = card;
            return card;
        } catch (IOException e) {
            throw new A2aException("agent card fetch failed: " + e.getMessage(), null, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new A2aException("interrupted");
        }
    }

    /** JSON-RPC endpoint: proxy.a2a.rpc-url, else the card's url, else the card URL's base. */
    public String rpcUrl() {
        if (props.getRpcUrl() != null && !props.getRpcUrl().isBlank()) {
            return props.getRpcUrl();
        }
        JsonNode card = fetchCard();
        String url = card.path("url").asText("");
        if (!url.isBlank()) {
            return url;
        }
        String cardUrl = props.getAgentCardUrl();
        int idx = cardUrl.indexOf("/.well-known/");
        if (idx > 0) {
            String base = cardUrl.substring(0, idx);
            log.warn("agent card has an empty url; falling back to {}", base);
            return base;
        }
        throw new A2aException("agent card has no url; set proxy.a2a.rpc-url (A2A_RPC_URL)");
    }

    @Override
    public boolean supportsStreaming() {
        String mode = props.getStreaming() == null ? "auto" : props.getStreaming().toLowerCase();
        if (mode.equals("true")) {
            return true;
        }
        if (mode.equals("false")) {
            return false;
        }
        try {
            return fetchCard().path("capabilities").path("streaming").asBoolean(false);
        } catch (A2aException e) {
            log.warn("could not read agent card, assuming no streaming: {}", e.getMessage());
            return false;
        }
    }

    // ------------------------------------------------------------------- rpc

    private String rpcBody(String method, OutgoingMessage msg) throws IOException {
        ObjectNode body = mapper.createObjectNode();
        body.put("jsonrpc", "2.0");
        body.put("id", UUID.randomUUID().toString());
        body.put("method", method);
        body.set("params", msg.toParams(mapper, props.isSendParamsMetadata()));
        String json = mapper.writeValueAsString(body);
        if (log.isDebugEnabled()) {
            log.debug("A2A {} -> {}", method, abbreviate(json));
        }
        return json;
    }

    /** Throws on a JSON-RPC error; returns {@code result} otherwise. */
    JsonNode unwrap(JsonNode payload) {
        JsonNode error = payload.get("error");
        if (error != null && !error.isNull()) {
            Integer code = error.hasNonNull("code") ? error.get("code").asInt() : null;
            throw new A2aException(error.path("message").asText(error.toString()), code);
        }
        JsonNode result = payload.get("result");
        if (result == null || !result.isObject()) {
            throw new A2aException("unexpected JSON-RPC payload: " + abbreviate(payload.toString()));
        }
        return result;
    }

    @Override
    public JsonNode send(OutgoingMessage msg) {
        try {
            HttpRequest req = request(rpcUrl(), "application/json")
                    .timeout(Duration.ofSeconds(props.getTimeoutSeconds()))
                    .POST(HttpRequest.BodyPublishers.ofString(rpcBody("message/send", msg)))
                    .build();
            HttpResponse<String> resp = http().send(req, HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() != 200) {
                throw new A2aException("HTTP " + resp.statusCode() + ": " + abbreviate(resp.body()));
            }
            if (log.isDebugEnabled()) {
                log.debug("A2A <- {}", abbreviate(resp.body()));
            }
            return unwrap(mapper.readTree(resp.body()));
        } catch (java.net.http.HttpTimeoutException e) {
            throw new A2aException("timeout after " + props.getTimeoutSeconds() + "s", null, e);
        } catch (IOException e) {
            throw new A2aException("A2A request failed: " + e.getMessage(), null, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new A2aException("interrupted");
        }
    }

    @Override
    public void stream(OutgoingMessage msg, Consumer<JsonNode> onResult) {
        HttpResponse<Stream<String>> resp;
        try {
            HttpRequest req = request(rpcUrl(), "text/event-stream")
                    // HttpRequest.timeout only covers the wait for response headers.
                    .timeout(Duration.ofSeconds(props.getTimeoutSeconds()))
                    .POST(HttpRequest.BodyPublishers.ofString(rpcBody("message/stream", msg)))
                    .build();
            resp = http().send(req, HttpResponse.BodyHandlers.ofLines());
        } catch (java.net.http.HttpTimeoutException e) {
            throw new A2aException("timeout after " + props.getTimeoutSeconds() + "s", null, e);
        } catch (IOException e) {
            throw new A2aException("A2A stream failed: " + e.getMessage(), null, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new A2aException("interrupted");
        }

        AtomicBoolean timedOut = new AtomicBoolean(false);
        try (Stream<String> lines = resp.body()) {
            if (resp.statusCode() != 200) {
                throw new A2aException("HTTP " + resp.statusCode() + ": " + abbreviate(String.join("\n", lines.limit(20).toList())));
            }
            // Whole-stream deadline: closing the body stream aborts a hung read.
            ScheduledFuture<?> deadline = watchdog.schedule(() -> {
                timedOut.set(true);
                lines.close();
            }, props.getTimeoutSeconds(), TimeUnit.SECONDS);
            try {
                String contentType = resp.headers().firstValue("Content-Type").orElse("");
                if (!contentType.contains("text/event-stream")) {
                    // Server answered with plain JSON: treat it as one event.
                    String body = String.join("\n", lines.toList());
                    onResult.accept(unwrap(mapper.readTree(body)));
                    return;
                }
                SseReader.read(lines.iterator(), data -> {
                    if (data.isBlank()) {
                        return;
                    }
                    if (log.isDebugEnabled()) {
                        log.debug("A2A SSE <- {}", abbreviate(data));
                    }
                    JsonNode payload;
                    try {
                        payload = mapper.readTree(data);
                    } catch (IOException e) {
                        log.warn("skipping non-JSON SSE data: {}", abbreviate(data));
                        return;
                    }
                    onResult.accept(unwrap(payload));
                });
            } finally {
                deadline.cancel(false);
            }
        } catch (A2aException e) {
            throw e;
        } catch (Exception e) {
            if (timedOut.get()) {
                throw new A2aException("timeout after " + props.getTimeoutSeconds() + "s", null, e);
            }
            throw new A2aException("A2A stream failed: " + e.getMessage(), null, e);
        }
        if (timedOut.get()) {
            throw new A2aException("timeout after " + props.getTimeoutSeconds() + "s");
        }
    }

    static String abbreviate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 400 ? s.substring(0, 400) + "…" : s;
    }
}
