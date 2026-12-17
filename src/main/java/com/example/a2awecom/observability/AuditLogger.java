package com.example.a2awecom.observability;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.example.a2awecom.config.ProxyProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * One JSON line per turn on the logger named "audit" (route it to its own file/collector in
 * production). Message text is NOT logged unless proxy.observability.audit-content=true,
 * because replies may contain data the permission guard exists to protect.
 */
@Component
public class AuditLogger {

    private static final Logger audit = LoggerFactory.getLogger("audit");

    private final ProxyProperties props;
    private final ObjectMapper mapper;

    public AuditLogger(ProxyProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    public void turn(String traceId, String channel, String userId, String sessionKey, String contextId,
                     String taskId, String state, String guardDecision, List<String> sensitiveTags,
                     String error, long elapsedMs, String requestText, String shownText) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event", "turn");
        m.put("trace_id", traceId);
        m.put("channel", channel);
        m.put("user_id", userId);
        m.put("session_key", sessionKey);
        m.put("context_id", contextId);
        m.put("task_id", taskId);
        m.put("state", state);
        m.put("guard", guardDecision);
        m.put("sensitive_tags", sensitiveTags);
        m.put("error", error);
        m.put("elapsed_ms", elapsedMs);
        if (props.getObservability().isAuditContent()) {
            m.put("request_text", requestText);
            m.put("shown_text", shownText);
        } else {
            m.put("request_chars", requestText == null ? 0 : requestText.length());
            m.put("shown_chars", shownText == null ? 0 : shownText.length());
        }
        try {
            audit.info(mapper.writeValueAsString(m));
        } catch (JsonProcessingException e) {
            audit.info(m.toString());
        }
    }
}
