package com.example.a2awecom.wecom;

import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.reply.ReplySink;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Turns a reply (snapshots + final) into WeCom stream frames for one callback req_id:
 * a "thinking" frame first, throttled snapshot frames (finish=false), then one finish=true frame,
 * all via {@link WecomWsClient#reply} (aibot_respond_msg).
 *
 * <p>WeCom replaces the displayed text with each frame's content, so every frame carries the full
 * text so far. If a frame is still waiting for its ack when the next snapshot arrives, that
 * snapshot is skipped; the final frame always goes out.
 */
public class StreamReplyPublisher implements ReplySink {

    private static final Logger log = LoggerFactory.getLogger(StreamReplyPublisher.class);

    private final WecomWsClient client;
    private final ObjectMapper mapper;
    private final String reqId;
    private final String streamId = UUID.randomUUID().toString().replace("-", "");
    private final long intervalMillis;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile long lastSent;
    private volatile String lastContent = "";
    private volatile boolean finished;

    public StreamReplyPublisher(WecomWsClient client, ObjectMapper mapper, ProxyProperties.Wecom cfg, String reqId) {
        this.client = client;
        this.mapper = mapper;
        this.reqId = reqId;
        this.intervalMillis = (long) (cfg.getStreamUpdateIntervalSeconds() * 1000);
    }

    /** Send the placeholder frame right away so the user sees the bot is working. */
    public void start(String thinkingText) {
        if (thinkingText != null && !thinkingText.isBlank()) {
            lock.lock();
            try {
                send(thinkingText, false);
            } finally {
                lock.unlock();
            }
        }
    }

    @Override
    public void update(String snapshot) {
        if (finished || snapshot == null || snapshot.isBlank() || snapshot.equals(lastContent)) {
            return;
        }
        if (System.currentTimeMillis() - lastSent < intervalMillis) {
            return;
        }
        if (!lock.tryLock()) {
            return;
        }
        try {
            if (!finished) {
                send(snapshot, false);
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void complete(String finalText) {
        lock.lock();
        try {
            if (finished) {
                return;
            }
            finished = true;
            send(finalText == null || finalText.isBlank() ? "（冇內容）" : finalText, true);
        } finally {
            lock.unlock();
            client.forget(reqId);
        }
    }

    private void send(String content, boolean finish) {
        try {
            client.reply(reqId, WecomProtocol.streamBody(mapper, streamId, content, finish));
            lastContent = content;
            lastSent = System.currentTimeMillis();
        } catch (Exception e) {
            log.warn("WeCom stream frame failed (finish={}): {}", finish, e.getMessage());
        }
    }
}
