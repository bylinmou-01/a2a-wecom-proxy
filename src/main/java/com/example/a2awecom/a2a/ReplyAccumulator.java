package com.example.a2awecom.a2a;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Folds A2A results (from message/send, or each SSE event of message/stream) into the reply
 * text shown to the user, plus the contextId / taskId / state to remember.
 *
 * <p>A2A v0.3.0 result kinds: "message", "task", "status-update", "artifact-update".
 *
 * <p>We do not know yet how HiAgent streams text, so merging is defensive:
 * <ul>
 *   <li>artifact-update follows the spec flag {@code append}</li>
 *   <li>repeated agent / status messages: if the new text starts with the old text it is a
 *       cumulative snapshot (replace), otherwise a delta (append)</li>
 * </ul>
 */
public class ReplyAccumulator {

    public static final Set<String> TERMINAL = Set.of("completed", "failed", "canceled", "rejected");
    public static final Set<String> INTERRUPTED = Set.of("input-required", "auth-required");

    private String contextId;
    private String taskId;
    private String state;
    private boolean finished;
    private String messageText = "";
    private final Map<String, String> artifacts = new LinkedHashMap<>();
    private int events;

    public synchronized void feed(JsonNode result) {
        if (result == null || !result.isObject()) {
            return;
        }
        events++;
        String kind = result.path("kind").asText("");
        if (kind.isEmpty()) {
            // Lenient with servers that omit "kind".
            if (result.has("status") && result.has("id")) kind = "task";
            else if (result.has("parts")) kind = "message";
            else if (result.has("artifact")) kind = "artifact-update";
            else if (result.has("status")) kind = "status-update";
        }
        if (result.hasNonNull("contextId")) {
            contextId = result.get("contextId").asText();
        }
        switch (kind) {
            case "message" -> {
                if (result.hasNonNull("taskId")) {
                    taskId = result.get("taskId").asText();
                }
                if (!"user".equals(result.path("role").asText("agent"))) {
                    messageText = merge(messageText, partsText(result.get("parts")));
                }
                if (!result.hasNonNull("taskId")) {
                    finished = true; // a bare Message is a complete answer
                    if (state == null) state = "completed";
                }
            }
            case "task" -> {
                if (result.hasNonNull("id")) taskId = result.get("id").asText();
                applyStatus(result.get("status"));
                JsonNode arts = result.get("artifacts");
                if (arts != null && arts.isArray()) {
                    for (JsonNode a : arts) applyArtifact(a, false);
                }
                if (state != null && (TERMINAL.contains(state) || INTERRUPTED.contains(state))) {
                    finished = true;
                }
            }
            case "status-update" -> {
                if (result.hasNonNull("taskId")) taskId = result.get("taskId").asText();
                applyStatus(result.get("status"));
                if (result.path("final").asBoolean(false)) finished = true;
            }
            case "artifact-update" -> {
                if (result.hasNonNull("taskId")) taskId = result.get("taskId").asText();
                applyArtifact(result.get("artifact"), result.path("append").asBoolean(false));
            }
            default -> { /* unknown kind, ignore */ }
        }
    }

    private void applyStatus(JsonNode status) {
        if (status == null || !status.isObject()) return;
        if (status.hasNonNull("state")) state = status.get("state").asText();
        JsonNode msg = status.get("message");
        if (msg != null && msg.isObject()) {
            messageText = merge(messageText, partsText(msg.get("parts")));
        }
    }

    private void applyArtifact(JsonNode artifact, boolean append) {
        if (artifact == null || !artifact.isObject()) return;
        String id = artifact.path("artifactId").asText(artifact.path("name").asText("artifact-" + artifacts.size()));
        String text = partsText(artifact.get("parts"));
        String old = artifacts.getOrDefault(id, "");
        artifacts.put(id, append ? old + text : text);
    }

    /** Concatenate text parts; data parts as JSON; file parts as a placeholder. */
    public static String partsText(JsonNode parts) {
        if (parts == null || !parts.isArray()) return "";
        StringBuilder sb = new StringBuilder();
        for (JsonNode p : parts) {
            String kind = p.path("kind").asText(p.path("type").asText(""));
            if (kind.equals("text") || (kind.isEmpty() && p.has("text"))) {
                sb.append(p.path("text").asText(""));
            } else if (kind.equals("data") && p.has("data")) {
                sb.append(p.get("data").toString());
            } else if (kind.equals("file")) {
                JsonNode f = p.path("file");
                sb.append("[file: ").append(f.path("name").asText(f.path("uri").asText("file"))).append(']');
            }
        }
        return sb.toString();
    }

    /** Snapshot-vs-delta heuristic. */
    public static String merge(String old, String add) {
        if (old == null || old.isEmpty()) return add == null ? "" : add;
        if (add == null || add.isEmpty()) return old;
        if (add.startsWith(old)) return add;
        if (old.endsWith(add)) return old;
        return old + add;
    }

    /** Best current reply text: message/status text, then artifact text. */
    public synchronized String text() {
        List<String> pieces = new ArrayList<>();
        String m = messageText.strip();
        if (!m.isEmpty()) pieces.add(m);
        String a = String.join("\n", artifacts.values().stream().filter(s -> !s.isEmpty()).toList()).strip();
        if (!a.isEmpty() && !pieces.contains(a)) pieces.add(a);
        String body = String.join("\n\n", pieces);
        if (body.isEmpty() && state != null) {
            switch (state) {
                case "failed" -> body = "（任務失敗，後端冇提供原因）";
                case "rejected" -> body = "（請求被拒絕）";
                case "auth-required" -> body = "（後端要求額外授權）";
                default -> { }
            }
        }
        return body;
    }

    public synchronized String contextId() { return contextId; }
    public synchronized String taskId() { return taskId; }
    public synchronized String state() { return state; }
    public synchronized boolean finished() { return finished; }
    public synchronized int events() { return events; }
}
