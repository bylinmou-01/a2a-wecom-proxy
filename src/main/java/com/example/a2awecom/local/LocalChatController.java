package com.example.a2awecom.local;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.a2awecom.a2a.A2aAgentClient;
import com.example.a2awecom.agent.ChatReply;
import com.example.a2awecom.agent.ChatRequest;
import com.example.a2awecom.reply.CollectingReplySink;
import com.example.a2awecom.reply.ReplyPipeline;
import com.example.a2awecom.session.Session;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Local test mode: talk to the A2A agent as any user over HTTP, without WeCom. Goes through the
 * same {@link ReplyPipeline} (session mapping, permission guard, audit) as WeCom does; only
 * WecomWsClient / MessageDispatcher / StreamReplyPublisher are bypassed.
 *
 * <p>No authentication: turn it off (LOCAL_API_ENABLED=false) anywhere other people can reach.
 */
@RestController
@RequestMapping("/local")
@ConditionalOnProperty(prefix = "proxy.local-api", name = "enabled", havingValue = "true", matchIfMissing = true)
public class LocalChatController {

    private final ReplyPipeline pipeline;
    private final A2aAgentClient client;

    public LocalChatController(ReplyPipeline pipeline, A2aAgentClient client) {
        this.pipeline = pipeline;
        this.client = client;
    }

    /** Body: {"user_id": "alice", "text": "...", "chat_type": "single|group", "chat_id": "..."} */
    @PostMapping("/chat")
    public ResponseEntity<Map<String, Object>> chat(@RequestBody Map<String, String> body) {
        String user = body.getOrDefault("user_id", "").strip();
        String text = body.getOrDefault("text", "");
        if (user.isEmpty() || text.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "user_id and text are required"));
        }
        ChatRequest req = new ChatRequest("local", user, text, body.getOrDefault("chat_type", "single"),
                body.getOrDefault("chat_id", ""), Map.of());
        CollectingReplySink sink = new CollectingReplySink();
        ReplyPipeline.Result r = pipeline.handle(req, sink, null);
        ChatReply reply = r.reply();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reply", r.shownText());
        out.put("agent_text", reply.text());
        out.put("stream_updates", sink.updates().size());
        out.put("session_key", reply.sessionKey());
        out.put("context_id", reply.contextId());
        out.put("task_id", reply.taskId());
        out.put("state", reply.state());
        out.put("reset", reply.reset());
        out.put("guard", r.guardDecision());
        out.put("trace_id", r.traceId());
        out.put("elapsed_ms", reply.elapsedMs());
        out.put("error", reply.error());
        return ResponseEntity.ok(out);
    }

    @GetMapping("/sessions")
    public List<Session> sessions() {
        return pipeline.invoker().store().all();
    }

    @DeleteMapping("/sessions/{key}")
    public Map<String, Object> delete(@PathVariable String key) {
        return Map.of("deleted", pipeline.invoker().store().delete(key));
    }

    @GetMapping("/card")
    public JsonNode card() {
        return client.fetchCard();
    }
}
