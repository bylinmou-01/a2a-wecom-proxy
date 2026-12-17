package com.example.a2awecom.a2a;

import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * One user turn to send to the agent.
 *
 * @param text      user text
 * @param contextId A2A contextId; null on a first turn in "server" context mode
 * @param taskId    only set while the previous task waits for input
 * @param metadata  copied into message.metadata (and params.metadata if enabled)
 */
public record OutgoingMessage(String text, String contextId, String taskId, Map<String, Object> metadata) {

    public OutgoingMessage withoutTask() {
        return new OutgoingMessage(text, contextId, null, metadata);
    }

    /** Build MessageSendParams for A2A v0.3.0. */
    public ObjectNode toParams(ObjectMapper mapper, boolean sendParamsMetadata) {
        ObjectNode message = mapper.createObjectNode();
        message.put("kind", "message");
        message.put("role", "user");
        message.put("messageId", UUID.randomUUID().toString());
        ObjectNode part = mapper.createObjectNode();
        part.put("kind", "text");
        part.put("text", text);
        message.putArray("parts").add(part);
        if (contextId != null && !contextId.isBlank()) {
            message.put("contextId", contextId);
        }
        if (taskId != null && !taskId.isBlank()) {
            message.put("taskId", taskId);
        }
        if (metadata != null && !metadata.isEmpty()) {
            message.set("metadata", mapper.valueToTree(metadata));
        }
        ObjectNode params = mapper.createObjectNode();
        params.set("message", message);
        params.putObject("configuration").putArray("acceptedOutputModes").add("text/plain");
        if (sendParamsMetadata && metadata != null && !metadata.isEmpty()) {
            params.set("metadata", mapper.valueToTree(metadata));
        }
        return params;
    }
}
