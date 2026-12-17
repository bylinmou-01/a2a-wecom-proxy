package com.example.a2awecom.agent;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.example.a2awecom.a2a.A2aAgentClient;
import com.example.a2awecom.a2a.A2aException;
import com.example.a2awecom.a2a.OutgoingMessage;
import com.example.a2awecom.a2a.ReplyAccumulator;
import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.session.Session;
import com.example.a2awecom.session.SessionStore;

/**
 * The only {@link AgentInvoker} of this phase: passes the user's text straight to the A2A agent
 * and keeps the user -> contextId mapping. Independent of WeCom.
 *
 * <pre>
 *   channel (WeCom / local HTTP / REPL / isolation runner)
 *        | ChatRequest
 *        v
 *   PassthroughAgentInvoker ---- SessionStore (session key -> contextId, taskId)
 *        | A2A message/stream (or message/send)
 *        v
 *   A2A agent
 * </pre>
 *
 * Rules:
 * <ul>
 *   <li>one session key per chat user, never shared</li>
 *   <li>per-key lock: one user's turns run one at a time; different users run in parallel</li>
 *   <li>reset commands drop the mapping, so the next turn gets a new contextId</li>
 *   <li>taskId is resent only while the last task is input-required / auth-required
 *       (A2A rejects messages to a finished task)</li>
 * </ul>
 */
@Service
public class PassthroughAgentInvoker implements AgentInvoker {

    private static final Logger log = LoggerFactory.getLogger(PassthroughAgentInvoker.class);

    private final A2aAgentClient client;
    private final SessionStore store;
    private final ProxyProperties props;
    private final Map<String, ReentrantLock> locks = new ConcurrentHashMap<>();
    private volatile Boolean streaming;

    public PassthroughAgentInvoker(A2aAgentClient client, SessionStore store, ProxyProperties props) {
        this.client = client;
        this.store = store;
        this.props = props;
    }

    @Override
    public SessionStore store() {
        return store;
    }

    /** "user": channel:userId. "user_in_chat": channel:chatId:userId for group chats. */
    @Override
    public String sessionKey(ChatRequest req) {
        if ("user_in_chat".equalsIgnoreCase(props.getSession().getScope())
                && "group".equals(req.chatType()) && req.chatId() != null && !req.chatId().isBlank()) {
            return req.channel() + ":" + req.chatId() + ":" + req.userId();
        }
        return req.channel() + ":" + req.userId();
    }

    @Override
    public boolean isReset(String text) {
        String t = text == null ? "" : text.strip().toLowerCase();
        return props.getSession().getResetCommands().stream().anyMatch(c -> c.strip().toLowerCase().equals(t));
    }

    private boolean useStreaming() {
        if (streaming == null) {
            streaming = client.supportsStreaming();
            log.info("A2A streaming: {}", streaming);
        }
        return streaming;
    }

    /** Forget the cached streaming decision (e.g. after changing the agent URL in tests). */
    public void resetStreamingDecision() {
        streaming = null;
    }

    private Map<String, Object> metadata(ChatRequest req) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(props.getA2a().getUserIdMetadataKey(), req.userId());
        m.put("channel", req.channel());
        m.put("chat_type", req.chatType());
        if (req.chatId() != null && !req.chatId().isBlank()) {
            m.put("chat_id", req.chatId());
        }
        if (req.extraMetadata() != null) {
            m.putAll(req.extraMetadata());
        }
        return m;
    }

    /**
     * Run one turn. Blocks until the agent finishes. {@code onUpdate} (nullable) receives the
     * full reply text so far each time it changes while streaming.
     */
    @Override
    public ChatReply invoke(ChatRequest req, Consumer<String> onUpdate) {
        String key = sessionKey(req);
        long started = System.currentTimeMillis();
        ReentrantLock lock = locks.computeIfAbsent(key, k -> new ReentrantLock(true));

        if (isReset(req.text())) {
            lock.lock();
            try {
                store.delete(key);
            } finally {
                lock.unlock();
            }
            log.info("session reset key={}", key);
            return new ChatReply(props.getSession().getResetReply(), key, null, null, null, true, null,
                    System.currentTimeMillis() - started);
        }

        lock.lock();
        try {
            Session session = store.get(key).orElseGet(() -> Session.create(key, req.userId(),
                    "client".equalsIgnoreCase(props.getA2a().getContextMode()) ? UUID.randomUUID().toString() : null));

            String taskId = null;
            if ("input_required".equalsIgnoreCase(props.getA2a().getReuseTask())
                    && session.taskState() != null && ReplyAccumulator.INTERRUPTED.contains(session.taskState())) {
                taskId = session.taskId();
            }
            OutgoingMessage msg = new OutgoingMessage(req.text(), session.contextId(), taskId, metadata(req));

            ReplyAccumulator acc = new ReplyAccumulator();
            String error = null;
            try {
                run(msg, acc, onUpdate);
            } catch (A2aException e) {
                if (taskId != null && acc.events() == 0) {
                    // A stale taskId is the likely cause: retry once without it, same contextId.
                    log.warn("A2A error with taskId={} ({}); retrying without taskId", taskId, e.getMessage());
                    acc = new ReplyAccumulator();
                    try {
                        run(msg.withoutTask(), acc, onUpdate);
                    } catch (A2aException e2) {
                        error = e2.getMessage();
                    }
                } else {
                    error = e.getMessage();
                }
            } catch (RuntimeException e) {
                log.error("A2A call failed", e);
                error = e.getClass().getSimpleName() + ": " + e.getMessage();
            }

            String contextId = session.contextId();
            if (acc.contextId() != null && !acc.contextId().equals(contextId)) {
                if (contextId != null) {
                    log.info("server returned contextId {} (we sent {}); adopting it", acc.contextId(), contextId);
                }
                contextId = acc.contextId();
            }
            Session updated = session.withResult(contextId,
                    acc.taskId() != null ? acc.taskId() : session.taskId(),
                    acc.state() != null ? acc.state() : session.taskState(),
                    error == null);
            store.save(updated);

            String text = acc.text();
            if (error != null) {
                log.error("A2A error key={}: {}", key, error);
                if (text.isBlank()) {
                    text = props.getWecom().getErrorText();
                }
            }
            if (text.isBlank()) {
                text = "（後端冇回覆內容）";
            }
            return new ChatReply(text, key, updated.contextId(), updated.taskId(), updated.taskState(), false, error,
                    System.currentTimeMillis() - started);
        } finally {
            lock.unlock();
        }
    }

    private void run(OutgoingMessage msg, ReplyAccumulator acc, Consumer<String> onUpdate) {
        if (useStreaming()) {
            String[] last = {""};
            try {
                client.stream(msg, result -> {
                    acc.feed(result);
                    String t = acc.text();
                    if (onUpdate != null && !t.isEmpty() && !t.equals(last[0])) {
                        last[0] = t;
                        onUpdate.accept(t);
                    }
                });
                return;
            } catch (A2aException e) {
                // -32601 method not found, -32004 unsupported operation (A2A spec)
                if (acc.events() == 0 && e.getCode() != null && (e.getCode() == -32601 || e.getCode() == -32004)) {
                    log.warn("streaming not supported ({}); falling back to message/send", e.getMessage());
                    streaming = false;
                } else {
                    throw e;
                }
            }
        }
        acc.feed(client.send(msg));
        if (onUpdate != null && !acc.text().isEmpty()) {
            onUpdate.accept(acc.text());
        }
    }
}
