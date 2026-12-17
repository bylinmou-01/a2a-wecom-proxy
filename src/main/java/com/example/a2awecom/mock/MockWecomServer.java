package com.example.a2awecom.mock;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.wecom.WecomProtocol;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Stand-in for the WeCom long-connection server (profile "mock-wecom"), built from the frame
 * format in the official SDKs. WebSocket at /mock-wecom; checks aibot_subscribe against
 * proxy.mock.wecom-bot-id / wecom-secret, acks ping and every reply.
 *
 * <p>POST /mock-wecom/push {"user_id","text","chat_type","chat_id","msgid"} sends an
 * aibot_msg_callback to the connected proxy and waits for the finish=true frame; the response
 * lists every stream frame's content. Sending the same msgid twice tests de-duplication.
 */
@Component
@RestController
@EnableWebSocket
@Profile("mock-wecom")
public class MockWecomServer extends TextWebSocketHandler implements WebSocketConfigurer {

    private static final Logger log = LoggerFactory.getLogger(MockWecomServer.class);

    private final ProxyProperties props;
    private final ObjectMapper mapper;
    private volatile WebSocketSession session;
    private volatile boolean subscribed;
    private final AtomicInteger pings = new AtomicInteger();
    private final Map<String, List<String>> frames = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<String>> finals = new ConcurrentHashMap<>();

    public MockWecomServer(ProxyProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(this, "/mock-wecom");
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession s) {
        session = new ConcurrentWebSocketSessionDecorator(s, 10_000, 1 << 20);
        subscribed = false;
        log.info("mock WeCom: client connected");
    }

    @Override
    public void afterConnectionClosed(WebSocketSession s, CloseStatus status) {
        subscribed = false;
        session = null;
    }

    @Override
    protected void handleTextMessage(WebSocketSession s, TextMessage message) throws IOException {
        JsonNode f = mapper.readTree(message.getPayload());
        String cmd = f.path("cmd").asText();
        String reqId = f.path("headers").path("req_id").asText();
        switch (cmd) {
            case WecomProtocol.CMD_SUBSCRIBE -> {
                boolean ok = props.getMock().getWecomBotId().equals(f.path("body").path("bot_id").asText())
                        && props.getMock().getWecomSecret().equals(f.path("body").path("secret").asText());
                subscribed = ok;
                ack(reqId, ok ? 0 : 40001, ok ? "ok" : "invalid bot_id or secret");
            }
            case WecomProtocol.CMD_PING -> {
                pings.incrementAndGet();
                ack(reqId, 0, "ok");
            }
            case WecomProtocol.CMD_RESPOND, WecomProtocol.CMD_RESPOND_WELCOME -> {
                JsonNode body = f.path("body");
                String content = body.path("stream").path("content")
                        .asText(body.path("text").path("content").asText(""));
                frames.computeIfAbsent(reqId, k -> new ArrayList<>()).add(content);
                ack(reqId, 0, "ok");
                if (body.path("stream").path("finish").asBoolean(false) || !"stream".equals(body.path("msgtype").asText())) {
                    CompletableFuture<String> fut = finals.get(reqId);
                    if (fut != null) {
                        fut.complete(content);
                    }
                }
            }
            default -> ack(reqId, 0, "ok");
        }
    }

    private void ack(String reqId, int code, String msg) throws IOException {
        ObjectNode a = mapper.createObjectNode();
        a.putObject("headers").put("req_id", reqId);
        a.put("errcode", code);
        a.put("errmsg", msg);
        session.sendMessage(new TextMessage(mapper.writeValueAsString(a)));
    }

    @GetMapping("/mock-wecom/status")
    public Map<String, Object> status() {
        return Map.of("connected", session != null, "subscribed", subscribed, "pings", pings.get());
    }

    @PostMapping("/mock-wecom/push")
    public ResponseEntity<Map<String, Object>> push(@RequestBody Map<String, String> req) throws Exception {
        WebSocketSession s = session;
        if (s == null || !subscribed) {
            return ResponseEntity.status(409).body(Map.of("error", "proxy not connected/subscribed"));
        }
        String reqId = "aibot_msg_callback_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 8);
        String msgid = req.getOrDefault("msgid", UUID.randomUUID().toString());
        String chatType = req.getOrDefault("chat_type", "single");
        ObjectNode body = mapper.createObjectNode();
        body.put("msgid", msgid);
        body.put("aibotid", props.getMock().getWecomBotId());
        if ("group".equals(chatType)) {
            body.put("chatid", req.getOrDefault("chat_id", "group-1"));
        }
        body.put("chattype", chatType);
        body.putObject("from").put("userid", req.getOrDefault("user_id", "alice"));
        body.put("msgtype", "text");
        body.putObject("text").put("content", req.getOrDefault("text", ""));
        CompletableFuture<String> fut = new CompletableFuture<>();
        finals.put(reqId, fut);
        s.sendMessage(new TextMessage(mapper.writeValueAsString(
                WecomProtocol.frame(mapper, WecomProtocol.CMD_MSG_CALLBACK, reqId, body))));
        long wait = Long.parseLong(req.getOrDefault("wait_ms", "60000"));
        String fin;
        try {
            fin = fut.get(wait, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            fin = null;
        } finally {
            finals.remove(reqId);
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("req_id", reqId);
        out.put("msgid", msgid);
        out.put("frames", frames.getOrDefault(reqId, List.of()));
        out.put("final", fin);
        return ResponseEntity.ok(out);
    }
}
