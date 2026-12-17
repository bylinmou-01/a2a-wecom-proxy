package com.example.a2awecom.reply;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.example.a2awecom.agent.AgentInvoker;
import com.example.a2awecom.agent.ChatReply;
import com.example.a2awecom.agent.ChatRequest;
import com.example.a2awecom.guard.ResponsePermissionGuard;
import com.example.a2awecom.observability.AuditLogger;
import com.example.a2awecom.observability.TraceContext;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * One user turn, for every channel:
 * AgentInvoker (A2A) -> ResponsePermissionGuard -> ReplySink, with traceId, metrics and audit.
 *
 * <p>The WeCom path passes a {@code StreamReplyPublisher}; the local test mode passes a
 * {@link CollectingReplySink}. Both see exactly the same guard behaviour.
 */
@Service
public class ReplyPipeline {

    private static final Logger log = LoggerFactory.getLogger(ReplyPipeline.class);

    private final AgentInvoker invoker;
    private final ResponsePermissionGuard guard;
    private final AuditLogger audit;
    private final MeterRegistry meters;

    public ReplyPipeline(AgentInvoker invoker, ResponsePermissionGuard guard, AuditLogger audit, MeterRegistry meters) {
        this.invoker = invoker;
        this.guard = guard;
        this.audit = audit;
        this.meters = meters;
    }

    public AgentInvoker invoker() {
        return invoker;
    }

    /** Result of a turn: the agent's reply and what the user was actually shown. */
    public record Result(ChatReply reply, String shownText, String traceId, String guardDecision,
                         List<String> sensitiveTags) {
    }

    /** Blocks until the turn is done. {@code traceId} may be null (a new one is made). */
    public Result handle(ChatRequest req, ReplySink sink, String traceId) {
        String tid = traceId != null ? traceId : TraceContext.newTraceId();
        try (TraceContext.Scope ignored = TraceContext.begin(tid)) {
            String key = invoker.sessionKey(req);
            ResponsePermissionGuard.Guarded guarded = guard.open(req, key, tid, sink);
            log.info("turn start channel={} user={} key={}", req.channel(), req.userId(), key);
            ChatReply reply = invoker.invoke(req, guarded::update);
            if (reply.reset()) {
                guarded.completeUnguarded(reply.text());
            } else {
                guarded.complete(reply.text());
            }
            ResponsePermissionGuard.Outcome o = guarded.outcome();

            meters.counter("proxy.turns", "channel", req.channel(),
                    "outcome", reply.reset() ? "reset" : reply.error() != null ? "error" : "ok").increment();
            meters.counter("proxy.guard.decisions", "decision", o.decision()).increment();
            meters.timer("proxy.turn.duration", "channel", req.channel())
                    .record(reply.elapsedMs(), TimeUnit.MILLISECONDS);
            audit.turn(tid, req.channel(), req.userId(), key, reply.contextId(), reply.taskId(), reply.state(),
                    o.decision(), o.tags(), reply.error(), reply.elapsedMs(), req.text(), o.shownText());
            log.info("turn done key={} state={} guard={} {}ms", key, reply.state(), o.decision(), reply.elapsedMs());
            return new Result(reply, o.shownText(), tid, o.decision(), o.tags());
        }
    }
}
