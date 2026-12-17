package com.example.a2awecom.wecom;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.ha.LeaderElector;
import com.example.a2awecom.network.OutboundProxy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * WeCom smart bot long connection on java.net.http.WebSocket (JDK 11+, no extra dependency).
 *
 * <p>Behaviour mirrors the official SDK:
 * <ul>
 *   <li>connect, send aibot_subscribe, wait for errcode 0</li>
 *   <li>ping every heartbeatSeconds; 2 unanswered pings = dead connection, reconnect</li>
 *   <li>backoff 1s, 2s, 4s ... capped at 30s</li>
 *   <li>replies sharing one req_id are sent one at a time, each waiting for its ack</li>
 *   <li>only the leader connects ({@link LeaderElector}): tryAcquire before connecting, renew every
 *       ttl/3 while connected (lost lease = close), release when the connection ends. With the
 *       default in-memory elector this instance is always leader.</li>
 * </ul>
 * Outbound only: no public URL or inbound port is needed. The URL is configurable for a
 * privately deployed WeCom.
 *
 * <p>Callback frames are handed to {@code onCallback} on the WeCom reader thread; the handler
 * must not block ({@link MessageDispatcher} hands them to a worker pool).
 */
public class WecomWsClient {

    private static final Logger log = LoggerFactory.getLogger(WecomWsClient.class);

    private final ProxyProperties.Wecom props;
    private final ProxyProperties.Ha ha;
    private final LeaderElector leader;
    private final ObjectMapper mapper;
    private final Consumer<JsonNode> onCallback;

    private final Map<String, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final Map<String, ReentrantLock> reqLocks = new ConcurrentHashMap<>();
    private final ReentrantLock sendLock = new ReentrantLock();
    private final AtomicInteger missedPongs = new AtomicInteger();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "wecom-heartbeat");
        t.setDaemon(true);
        return t;
    });

    private volatile WebSocket ws;
    private volatile boolean authenticated;
    private volatile boolean stopping;
    private volatile CountDownLatch closed = new CountDownLatch(1);
    private Thread runner;

    public WecomWsClient(ProxyProperties.Wecom props, ProxyProperties.Ha ha, LeaderElector leader,
                         ObjectMapper mapper, Consumer<JsonNode> onCallback) {
        this.props = props;
        this.ha = ha;
        this.leader = leader;
        this.mapper = mapper;
        this.onCallback = onCallback;
    }

    public boolean isConnected() {
        return ws != null && authenticated;
    }

    /** Start the connect / reconnect loop on a background thread. */
    public synchronized void start() {
        if (runner != null) {
            return;
        }
        if (props.getBotId().isBlank() || props.getBotSecret().isBlank()) {
            throw new IllegalStateException("proxy.wecom.bot-id / bot-secret (WECOM_BOT_ID / WECOM_BOT_SECRET) are not set");
        }
        stopping = false;
        runner = new Thread(this::loop, "wecom-connection");
        runner.setDaemon(true);
        runner.start();
    }

    public synchronized void stop() {
        stopping = true;
        WebSocket w = ws;
        if (w != null) {
            w.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown");
            w.abort();
        }
        closed.countDown();
        if (runner != null) {
            runner.interrupt();
            runner = null;
        }
        scheduler.shutdownNow();
    }

    private void loop() {
        int attempt = 0;
        while (!stopping) {
            boolean wasAuthenticated = false;
            try {
                if (!awaitLeadership()) {
                    return;
                }
                wasAuthenticated = connectOnce();
            } catch (WecomAuthException e) {
                log.error("WeCom subscribe rejected, not retrying: {}", e.getMessage());
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception e) {
                log.warn("WeCom connection error: {}", e.toString());
            } finally {
                releaseLeadership();
            }
            if (stopping) {
                return;
            }
            attempt = wasAuthenticated ? 1 : attempt + 1;
            int limit = props.getMaxReconnectAttempts();
            if (limit != -1 && attempt > limit) {
                log.error("WeCom: gave up after {} reconnect attempts", limit);
                return;
            }
            long delay = Math.min(1L << Math.min(attempt - 1, 5), 30);
            log.info("WeCom reconnecting in {}s (attempt {})", delay, attempt);
            try {
                Thread.sleep(delay * 1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** Hot standby: wait here until this instance holds the leader lock. False if stopping. */
    private boolean awaitLeadership() throws InterruptedException {
        boolean logged = false;
        while (!stopping) {
            try {
                if (leader.tryAcquire()) {
                    if (logged) {
                        log.info("instance {} is now leader", leader.instanceId());
                    }
                    return true;
                }
            } catch (RuntimeException e) {
                log.warn("leader election error: {}", e.toString());
            }
            if (!logged) {
                log.info("instance {} on standby (another instance holds the WeCom connection)", leader.instanceId());
                logged = true;
            }
            Thread.sleep(ha.getStandbyRetrySeconds() * 1000L);
        }
        return false;
    }

    private void releaseLeadership() {
        try {
            leader.release();
        } catch (RuntimeException e) {
            log.warn("leader release failed: {}", e.toString());
        }
    }

    private void renewLeadership() {
        try {
            if (!leader.renew()) {
                log.warn("leader lease lost; closing WeCom connection");
                closed.countDown();
            }
        } catch (RuntimeException e) {
            log.warn("leader renew failed ({}); closing WeCom connection", e.toString());
            closed.countDown();
        }
    }

    /** One connection lifetime. Returns true if it got authenticated before closing. */
    private boolean connectOnce() throws Exception {
        authenticated = false;
        missedPongs.set(0);
        closed = new CountDownLatch(1);
        HttpClient.Builder hb = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15));
        OutboundProxy.configure(hb, props.getProxyHost(), props.getProxyPort(), props.getProxyUser(),
                props.getProxyPassword());
        log.info("WeCom connecting to {} {}", props.getWsUrl(),
                OutboundProxy.describe(props.getProxyHost(), props.getProxyPort(), props.getProxyUser()));
        WebSocket socket = hb.build().newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .buildAsync(URI.create(props.getWsUrl()), new Listener())
                .get(20, TimeUnit.SECONDS);
        ws = socket;
        ScheduledFuture<?> heartbeat = null;
        ScheduledFuture<?> renew = null;
        try {
            ObjectNode sub = WecomProtocol.subscribe(mapper, props.getBotId(), props.getBotSecret());
            String subReqId = sub.path("headers").path("req_id").asText();
            CompletableFuture<JsonNode> ack = new CompletableFuture<>();
            pending.put(subReqId, ack);
            sendRaw(sub);
            JsonNode res;
            try {
                res = ack.get(15, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                throw new IOException("no answer to aibot_subscribe within 15s");
            }
            int code = res.path("errcode").asInt(0);
            if (code != 0) {
                throw new WecomAuthException("errcode=" + code + " errmsg=" + res.path("errmsg").asText());
            }
            authenticated = true;
            log.info("WeCom authenticated");
            heartbeat = scheduler.scheduleAtFixedRate(this::heartbeat, props.getHeartbeatSeconds(),
                    props.getHeartbeatSeconds(), TimeUnit.SECONDS);
            long renewEvery = Math.max(1, ha.getLeaderTtlSeconds() / 3);
            renew = scheduler.scheduleAtFixedRate(this::renewLeadership, renewEvery, renewEvery, TimeUnit.SECONDS);
            closed.await();
            return true;
        } finally {
            if (heartbeat != null) {
                heartbeat.cancel(false);
            }
            if (renew != null) {
                renew.cancel(false);
            }
            authenticated = false;
            ws = null;
            failPending("WeCom connection closed");
            socket.abort();
        }
    }

    private void heartbeat() {
        try {
            if (missedPongs.get() >= 2) {
                log.warn("WeCom: 2 heartbeats unanswered, reconnecting");
                closed.countDown();
                return;
            }
            missedPongs.incrementAndGet();
            sendRaw(WecomProtocol.ping(mapper));
        } catch (Exception e) {
            log.warn("WeCom heartbeat failed: {}", e.toString());
        }
    }

    private void failPending(String reason) {
        pending.values().forEach(f -> f.completeExceptionally(new IOException(reason)));
        pending.clear();
    }

    /** JDK WebSocket allows one outstanding send at a time, so all sends go through this lock. */
    private void sendRaw(JsonNode frame) throws IOException {
        WebSocket w = ws;
        if (w == null) {
            throw new IOException("WeCom websocket not connected");
        }
        String json = mapper.writeValueAsString(frame);
        sendLock.lock();
        try {
            w.sendText(json, true).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IOException("WeCom send failed: " + e.getMessage(), e);
        } finally {
            sendLock.unlock();
        }
    }

    /**
     * Send one reply frame for {@code reqId} and wait for WeCom's ack. Frames for the same req_id
     * are serialised: the next is sent only after the previous ack (or its timeout).
     */
    public JsonNode reply(String reqId, JsonNode body, String cmd) throws IOException {
        ReentrantLock lock = reqLocks.computeIfAbsent(reqId, k -> new ReentrantLock(true));
        lock.lock();
        try {
            CompletableFuture<JsonNode> ack = new CompletableFuture<>();
            pending.put(reqId, ack);
            try {
                sendRaw(WecomProtocol.frame(mapper, cmd, reqId, body));
                JsonNode res = ack.get(props.getReplyAckTimeoutSeconds(), TimeUnit.SECONDS);
                int code = res.path("errcode").asInt(0);
                if (code != 0) {
                    throw new IOException("WeCom rejected " + cmd + ": errcode=" + code + " errmsg=" + res.path("errmsg").asText());
                }
                return res;
            } catch (TimeoutException e) {
                throw new IOException("no ack for " + cmd + " req_id=" + reqId);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            } catch (java.util.concurrent.ExecutionException e) {
                throw new IOException(e.getCause().getMessage(), e.getCause());
            } finally {
                pending.remove(reqId, ack);
            }
        } finally {
            lock.unlock();
        }
    }

    public JsonNode reply(String reqId, JsonNode body) throws IOException {
        return reply(reqId, body, WecomProtocol.CMD_RESPOND);
    }

    /** Drop the per-req_id lock once a callback is fully answered. */
    public void forget(String reqId) {
        reqLocks.remove(reqId);
    }

    /** Proactive push (aibot_send_msg). Not used by the default flow. */
    public JsonNode sendMessage(String chatId, ObjectNode body) throws IOException {
        String reqId = WecomProtocol.reqId(WecomProtocol.CMD_SEND);
        ObjectNode b = body.deepCopy();
        b.put("chatid", chatId);
        try {
            return reply(reqId, b, WecomProtocol.CMD_SEND);
        } finally {
            forget(reqId);
        }
    }

    private void onFrame(String text) {
        JsonNode frame;
        try {
            frame = mapper.readTree(text);
        } catch (IOException e) {
            log.warn("WeCom: non-JSON frame: {}", text.length() > 200 ? text.substring(0, 200) : text);
            return;
        }
        String cmd = frame.path("cmd").asText("");
        String reqId = frame.path("headers").path("req_id").asText("");
        if (cmd.equals(WecomProtocol.CMD_MSG_CALLBACK) || cmd.equals(WecomProtocol.CMD_EVENT_CALLBACK)) {
            onCallback.accept(frame);
            return;
        }
        CompletableFuture<JsonNode> f = pending.remove(reqId);
        if (f != null) {
            f.complete(frame);
            return;
        }
        if (reqId.startsWith(WecomProtocol.CMD_PING)) {
            missedPongs.set(0);
            return;
        }
        log.debug("WeCom: unhandled frame {}", text);
    }

    private final class Listener implements WebSocket.Listener {
        private final StringBuilder buf = new StringBuilder();

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buf.append(data);
            if (last) {
                String text = buf.toString();
                buf.setLength(0);
                try {
                    onFrame(text);
                } catch (RuntimeException e) {
                    log.error("WeCom frame handling failed", e);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            log.warn("WeCom websocket closed: {} {}", statusCode, reason);
            failPending("WeCom websocket closed: " + statusCode);
            closed.countDown();
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            log.warn("WeCom websocket error: {}", error.toString());
            failPending("WeCom websocket error: " + error);
            closed.countDown();
        }
    }

    static final class WecomAuthException extends Exception {
        WecomAuthException(String msg) {
            super(msg);
        }
    }
}
