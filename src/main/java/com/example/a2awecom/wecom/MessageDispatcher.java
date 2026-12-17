package com.example.a2awecom.wecom;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.a2awecom.agent.ChatRequest;
import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.ha.IdempotencyStore;
import com.example.a2awecom.observability.TraceContext;
import com.example.a2awecom.reply.ReplyPipeline;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * Receives callback frames from {@link WecomWsClient} (on its reader thread) and:
 * <ol>
 *   <li>drops duplicates by msgid ({@link IdempotencyStore}; in memory, or Redis SETNX)</li>
 *   <li>binds the callback's req_id to a {@link StreamReplyPublisher} (every reply frame for this
 *       message must carry that req_id)</li>
 *   <li>hands the turn to a worker thread: ChatRequest -> {@link ReplyPipeline}</li>
 * </ol>
 * Event callbacks: enter_chat gets the optional welcome text; other events are logged only.
 */
public class MessageDispatcher {

    private static final Logger log = LoggerFactory.getLogger(MessageDispatcher.class);

    private final ProxyProperties.Wecom cfg;
    private final ObjectMapper mapper;
    private final ReplyPipeline pipeline;
    private final IdempotencyStore idempotency;
    private final MeterRegistry meters;
    private final ExecutorService workers;
    private volatile WecomWsClient client;

    public MessageDispatcher(ProxyProperties.Wecom cfg, ObjectMapper mapper, ReplyPipeline pipeline,
                             IdempotencyStore idempotency, MeterRegistry meters) {
        this.cfg = cfg;
        this.mapper = mapper;
        this.pipeline = pipeline;
        this.idempotency = idempotency;
        this.meters = meters;
        AtomicInteger n = new AtomicInteger();
        this.workers = new ThreadPoolExecutor(cfg.getWorkerThreads(), cfg.getWorkerThreads(), 60, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(1000), r -> {
                    Thread t = new Thread(r, "wecom-worker-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                });
    }

    public void attach(WecomWsClient client) {
        this.client = client;
    }

    public void shutdown() {
        workers.shutdown();
    }

    /** Called on the WebSocket reader thread; must return quickly. */
    public void onFrame(JsonNode frame) {
        String cmd = frame.path("cmd").asText("");
        String reqId = frame.path("headers").path("req_id").asText("");
        JsonNode body = frame.path("body");
        if (WecomProtocol.CMD_MSG_CALLBACK.equals(cmd)) {
            String msgid = body.path("msgid").asText("");
            String dedupKey = msgid.isBlank() ? "req:" + reqId : msgid;
            if (!idempotency.firstSeen(dedupKey)) {
                log.info("duplicate WeCom message {} dropped", dedupKey);
                meters.counter("proxy.wecom.duplicates").increment();
                return;
            }
            submit(() -> handleMessage(reqId, body));
        } else if (WecomProtocol.CMD_EVENT_CALLBACK.equals(cmd)) {
            submit(() -> handleEvent(reqId, body));
        }
    }

    private void submit(Runnable r) {
        try {
            workers.execute(r);
        } catch (RejectedExecutionException e) {
            log.error("WeCom worker queue full; message dropped");
            meters.counter("proxy.wecom.rejected").increment();
        }
    }

    private void handleMessage(String reqId, JsonNode body) {
        String traceId = TraceContext.newTraceId();
        try (TraceContext.Scope ignored = TraceContext.begin(traceId)) {
            WecomWsClient c = client;
            String userId = body.path("from").path("userid").asText("");
            String chatType = body.path("chattype").asText("single");
            String chatId = body.path("chatid").asText("");
            String text = WecomProtocol.extractText(body);
            if ("group".equals(chatType)) {
                text = WecomProtocol.stripLeadingMentions(text);
            }
            log.info("WeCom message msgid={} type={} chat={} user={}", body.path("msgid").asText(),
                    body.path("msgtype").asText(), chatType, userId);
            StreamReplyPublisher publisher = new StreamReplyPublisher(c, mapper, cfg, reqId);
            if (userId.isBlank()) {
                log.warn("WeCom message without from.userid; ignored");
                return;
            }
            if (text.isBlank()) {
                publisher.complete(cfg.getUnsupportedText());
                return;
            }
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("wecom_msgid", body.path("msgid").asText(""));
            extra.put("wecom_aibotid", body.path("aibotid").asText(""));
            ChatRequest req = new ChatRequest("wecom", userId, text, chatType, chatId, extra);
            publisher.start(cfg.getThinkingText());
            try {
                pipeline.handle(req, publisher, traceId);
            } catch (RuntimeException e) {
                log.error("turn failed", e);
                publisher.complete(cfg.getErrorText());
            }
        }
    }

    private void handleEvent(String reqId, JsonNode body) {
        String type = body.path("event").path("eventtype").asText("");
        log.info("WeCom event {}", type);
        if ("enter_chat".equals(type) && cfg.getWelcomeText() != null && !cfg.getWelcomeText().isBlank()) {
            try {
                client.reply(reqId, WecomProtocol.textBody(mapper, cfg.getWelcomeText()),
                        WecomProtocol.CMD_RESPOND_WELCOME);
            } catch (Exception e) {
                log.warn("welcome reply failed: {}", e.getMessage());
            } finally {
                client.forget(reqId);
            }
        }
    }
}
