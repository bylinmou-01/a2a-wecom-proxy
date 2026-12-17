package com.example.a2awecom.guard;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.a2awecom.agent.ChatRequest;
import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.reply.ReplySink;

/**
 * Sits between the agent's streamed reply and the channel.
 *
 * <ul>
 *   <li>While the text so far is not sensitive, snapshots pass straight through (incremental).</li>
 *   <li>Once a snapshot is sensitive, forwarding stops and the rest is buffered until the final
 *       text.</li>
 *   <li>On the final text: if it (or any earlier snapshot) was sensitive, ask the
 *       {@link PermissionProvider}; show the original, the redacted text, or the denied text.
 *       If the provider is unavailable: {@code fail-open} shows the original, otherwise the
 *       unavailable text.</li>
 * </ul>
 *
 * Because WeCom stream content replaces the previous content, the final frame overwrites any
 * non-sensitive prefix already on screen.
 */
public class ResponsePermissionGuard {

    private static final Logger log = LoggerFactory.getLogger(ResponsePermissionGuard.class);

    private final ProxyProperties.Guard cfg;
    private final SensitiveContentDetector detector;
    private final PermissionProvider provider;

    public ResponsePermissionGuard(ProxyProperties.Guard cfg, SensitiveContentDetector detector,
                                   PermissionProvider provider) {
        this.cfg = cfg;
        this.detector = detector;
        this.provider = provider;
    }

    /** Result of guarding one reply, for audit/metrics. */
    public record Outcome(String shownText, boolean sensitive, String decision, List<String> tags) {
    }

    /** Wrap {@code downstream} for one turn. */
    public Guarded open(ChatRequest req, String sessionKey, String traceId, ReplySink downstream) {
        return new Guarded(req, sessionKey, traceId, downstream);
    }

    public final class Guarded implements ReplySink {

        private final ChatRequest req;
        private final String sessionKey;
        private final String traceId;
        private final ReplySink downstream;
        private final AtomicBoolean held = new AtomicBoolean(false);
        private volatile List<String> heldTags = List.of();
        private volatile Outcome outcome;

        private Guarded(ChatRequest req, String sessionKey, String traceId, ReplySink downstream) {
            this.req = req;
            this.sessionKey = sessionKey;
            this.traceId = traceId;
            this.downstream = downstream;
        }

        @Override
        public void update(String snapshot) {
            if (!cfg.isEnabled()) {
                downstream.update(snapshot);
                return;
            }
            if (held.get()) {
                return;
            }
            List<String> tags = detector.detect(snapshot);
            if (!tags.isEmpty()) {
                heldTags = tags;
                held.set(true);
                log.info("reply marked sensitive {}; buffering until final", tags);
                return;
            }
            downstream.update(snapshot);
        }

        @Override
        public void complete(String finalText) {
            Outcome o = decide(finalText);
            outcome = o;
            downstream.complete(o.shownText());
        }

        /** Final complete without permission logic (reset replies, proxy-generated errors). */
        public void completeUnguarded(String text) {
            outcome = new Outcome(text, false, "bypass", List.of());
            downstream.complete(text);
        }

        public Outcome outcome() {
            return outcome;
        }

        private Outcome decide(String finalText) {
            if (!cfg.isEnabled()) {
                return new Outcome(finalText, false, "disabled", List.of());
            }
            List<String> tags = detector.detect(finalText);
            if (tags.isEmpty()) {
                tags = heldTags;
            }
            if (tags.isEmpty()) {
                return new Outcome(finalText, false, "not_sensitive", List.of());
            }
            PermissionCheckRequest pr = new PermissionCheckRequest(traceId, req.channel(), req.userId(), sessionKey,
                    req.chatType(), req.chatId(), finalText, tags);
            try {
                PermissionDecision d = provider.check(pr);
                if (!d.allowed()) {
                    return new Outcome(cfg.getDeniedText(), true, "denied", tags);
                }
                if (d.redactedContent() != null) {
                    return new Outcome(d.redactedContent(), true, "redacted", tags);
                }
                return new Outcome(finalText, true, "allowed", tags);
            } catch (PermissionUnavailableException e) {
                log.warn("permission check unavailable: {}", e.getMessage());
                return cfg.isFailOpen()
                        ? new Outcome(finalText, true, "unavailable_fail_open", tags)
                        : new Outcome(cfg.getUnavailableText(), true, "unavailable", tags);
            }
        }
    }
}
