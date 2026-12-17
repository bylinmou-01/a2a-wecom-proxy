package com.example.a2awecom.mock;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.a2awecom.config.ProxyProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Stand-in for the HiAgent A2A agent (profile "mock-agent"). Speaks A2A 0.3.0 JSON-RPC
 * (message/send, message/stream over SSE), requires the Apikey header, and keeps a little
 * per-user state so isolation can be tested:
 *
 * <ul>
 *   <li>"我叫 X" remembers a name; "我叫咩名？" answers it</li>
 *   <li>"申請 SYSTEM ROLE" returns input-required (asks to confirm); "確認" on that task completes it,
 *       mimicking a multi-turn form chatflow</li>
 *   <li>"機密" returns a reply containing 機密 (to exercise the permission guard)</li>
 * </ul>
 *
 * Who "the user" is depends on proxy.mock.identity: context (by contextId), metadata (by
 * params.message.metadata.user_id) or none (one shared state, to show what a leak looks like).
 * The real HiAgent behaviour is unknown; this mock only encodes our assumptions.
 */
@RestController
@RequestMapping("/mock-a2a")
@Profile("mock-agent")
public class MockA2aAgentController {

    private static final Pattern NAME = Pattern.compile("^我叫\\s*([^？?\\s]+)$");
    private static final Pattern APPLY = Pattern.compile("^申請\\s+(\\S+)\\s+(\\S+)$");

    private final ProxyProperties props;
    private final ObjectMapper mapper;
    private final Map<String, String> names = new ConcurrentHashMap<>();
    /** taskId -> [state, identity, summary] */
    private final Map<String, String[]> tasks = new ConcurrentHashMap<>();

    public MockA2aAgentController(ProxyProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    @GetMapping("/.well-known/agent-card.json")
    public JsonNode card(HttpServletRequest req) {
        String base = req.getRequestURL().toString().replaceFirst("/mock-a2a/.*$", "");
        ObjectNode c = mapper.createObjectNode();
        c.put("name", "Mock HiAgent A2A agent");
        c.put("description", "Local mock for testing the proxy");
        c.put("protocolVersion", "0.3.0");
        c.put("version", "0.0.1");
        c.put("url", base + "/mock-a2a/rpc");
        c.put("preferredTransport", "JSONRPC");
        c.putObject("capabilities").put("streaming", true);
        c.putArray("defaultInputModes").add("text/plain");
        c.putArray("defaultOutputModes").add("text/plain");
        c.putArray("skills");
        c.putObject("securitySchemes").putObject("apiKeyAuth").put("type", "apiKey").put("in", "header")
                .put("name", "Apikey");
        c.putArray("security").addObject().putArray("apiKeyAuth");
        return c;
    }

    @PostMapping("/rpc")
    public void rpc(@RequestBody JsonNode body, HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Object id = body.has("id") ? mapper.treeToValue(body.get("id"), Object.class) : null;
        if (!props.getMock().getApiKey().equals(req.getHeader("Apikey"))) {
            resp.setStatus(401);
            writeJson(resp, error(id, -32000, "invalid Apikey"));
            return;
        }
        String method = body.path("method").asText();
        JsonNode msg = body.path("params").path("message");
        if (!method.equals("message/send") && !method.equals("message/stream")) {
            writeJson(resp, error(id, -32601, "Method not found"));
            return;
        }
        Turn t;
        try {
            t = answer(msg);
        } catch (RpcError e) {
            writeJson(resp, error(id, e.code, e.getMessage()));
            return;
        }
        if (method.equals("message/send")) {
            writeJson(resp, result(id, task(t)));
            return;
        }
        resp.setContentType("text/event-stream");
        resp.setCharacterEncoding("UTF-8");
        PrintWriter w = resp.getWriter();
        sse(w, result(id, statusUpdate(t, "working", null, false)));
        String artifactId = UUID.randomUUID().toString();
        List<String> chunks = chunks(t.text);
        for (int i = 0; i < chunks.size(); i++) {
            sleep();
            ObjectNode a = mapper.createObjectNode();
            a.put("kind", "artifact-update");
            a.put("taskId", t.taskId);
            a.put("contextId", t.contextId);
            a.put("append", i > 0);
            a.put("lastChunk", i == chunks.size() - 1);
            ObjectNode art = a.putObject("artifact");
            art.put("artifactId", artifactId);
            art.putArray("parts").addObject().put("kind", "text").put("text", chunks.get(i));
            sse(w, result(id, a));
        }
        sleep();
        sse(w, result(id, statusUpdate(t, t.state, t.state.equals("input-required") ? t.text : null, true)));
    }

    private record Turn(String contextId, String taskId, String state, String text) {
    }

    private static final class RpcError extends Exception {
        final int code;

        RpcError(int code, String msg) {
            super(msg);
            this.code = code;
        }
    }

    private Turn answer(JsonNode msg) throws RpcError {
        String text = "";
        for (JsonNode p : msg.path("parts")) {
            if ("text".equals(p.path("kind").asText())) {
                text += p.path("text").asText();
            }
        }
        text = text.strip();
        String contextId = msg.hasNonNull("contextId") ? msg.get("contextId").asText() : UUID.randomUUID().toString();
        String who = switch (props.getMock().getIdentity()) {
            case "metadata" -> "user:" + msg.path("metadata").path("user_id").asText("");
            case "none" -> "everyone";
            default -> "ctx:" + contextId;
        };
        String incomingTask = msg.hasNonNull("taskId") ? msg.get("taskId").asText() : null;
        if (incomingTask != null) {
            String[] t = tasks.get(incomingTask);
            if (t == null) {
                throw new RpcError(-32001, "Task not found");
            }
            if (!t[0].equals("input-required")) {
                throw new RpcError(-32002, "Task cannot be continued (terminal state)");
            }
            if (text.equals("確認")) {
                t[0] = "completed";
                return new Turn(contextId, incomingTask, "completed", "已提交：" + t[2] + "。");
            }
            t[0] = "canceled";
            return new Turn(contextId, incomingTask, "canceled", "已取消申請。");
        }
        String taskId = UUID.randomUUID().toString();
        Matcher m;
        if ((m = NAME.matcher(text)).matches()) {
            names.put(who, m.group(1));
            return done(contextId, taskId, "好，記住咗你叫 " + m.group(1) + "。");
        }
        if (text.startsWith("我叫咩名")) {
            String n = names.get(who);
            return done(contextId, taskId, n == null ? "我唔知你叫咩名。" : "你叫 " + n + "。");
        }
        if ((m = APPLY.matcher(text)).matches()) {
            String summary = "系統 " + m.group(1) + "，角色 " + m.group(2);
            tasks.put(taskId, new String[] {"input-required", who, summary});
            return new Turn(contextId, taskId, "input-required", "請確認申請：" + summary + "。回覆「確認」提交。");
        }
        if (text.contains("機密")) {
            return done(contextId, taskId, "呢份係機密資料：項目 X 預算 123 萬。");
        }
        return done(contextId, taskId, "（mock）你講咗：" + text);
    }

    private Turn done(String contextId, String taskId, String text) {
        tasks.put(taskId, new String[] {"completed", "", ""});
        return new Turn(contextId, taskId, "completed", text);
    }

    private List<String> chunks(String text) {
        List<String> out = new ArrayList<>();
        int size = Math.max(1, (text.length() + 2) / 3);
        for (int i = 0; i < text.length(); i += size) {
            out.add(text.substring(i, Math.min(text.length(), i + size)));
        }
        if (out.isEmpty()) {
            out.add("");
        }
        return out;
    }

    private ObjectNode message(String contextId, String taskId, String text) {
        ObjectNode m = mapper.createObjectNode();
        m.put("kind", "message");
        m.put("role", "agent");
        m.put("messageId", UUID.randomUUID().toString());
        m.put("contextId", contextId);
        m.put("taskId", taskId);
        m.putArray("parts").addObject().put("kind", "text").put("text", text);
        return m;
    }

    private ObjectNode task(Turn t) {
        ObjectNode o = mapper.createObjectNode();
        o.put("kind", "task");
        o.put("id", t.taskId);
        o.put("contextId", t.contextId);
        ObjectNode st = o.putObject("status");
        st.put("state", t.state);
        if (t.state.equals("input-required")) {
            st.set("message", message(t.contextId, t.taskId, t.text));
        } else {
            ArrayNode arts = o.putArray("artifacts");
            ObjectNode a = arts.addObject();
            a.put("artifactId", UUID.randomUUID().toString());
            a.putArray("parts").addObject().put("kind", "text").put("text", t.text);
        }
        return o;
    }

    private ObjectNode statusUpdate(Turn t, String state, String messageText, boolean fin) {
        ObjectNode o = mapper.createObjectNode();
        o.put("kind", "status-update");
        o.put("taskId", t.taskId);
        o.put("contextId", t.contextId);
        o.put("final", fin);
        ObjectNode st = o.putObject("status");
        st.put("state", state);
        if (messageText != null) {
            st.set("message", message(t.contextId, t.taskId, messageText));
        }
        return o;
    }

    private ObjectNode result(Object id, JsonNode result) {
        ObjectNode r = mapper.createObjectNode();
        r.put("jsonrpc", "2.0");
        r.set("id", mapper.valueToTree(id));
        r.set("result", result);
        return r;
    }

    private ObjectNode error(Object id, int code, String message) {
        ObjectNode r = mapper.createObjectNode();
        r.put("jsonrpc", "2.0");
        r.set("id", mapper.valueToTree(id));
        r.putObject("error").put("code", code).put("message", message);
        return r;
    }

    private void writeJson(HttpServletResponse resp, JsonNode node) throws IOException {
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");
        resp.getOutputStream().write(mapper.writeValueAsString(node).getBytes(StandardCharsets.UTF_8));
    }

    private void sse(PrintWriter w, JsonNode node) throws IOException {
        w.write("data: " + mapper.writeValueAsString(node) + "\n\n");
        w.flush();
    }

    private void sleep() {
        try {
            Thread.sleep(props.getMock().getChunkDelayMs());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
