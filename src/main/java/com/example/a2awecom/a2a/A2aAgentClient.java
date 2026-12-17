package com.example.a2awecom.a2a;

import java.util.function.Consumer;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * What the bridge needs from an A2A agent. The default implementation is
 * {@link JsonRpcA2aAgentClient} (plain JDK HttpClient). To use the official a2a-java SDK instead,
 * implement this interface and register it as the A2aAgentClient bean.
 */
public interface A2aAgentClient {

    /** GET the agent card. */
    JsonNode fetchCard();

    /** Whether to call message/stream (true) or message/send (false). */
    boolean supportsStreaming();

    /** message/send: returns the JSON-RPC result (a Task or a Message). */
    JsonNode send(OutgoingMessage message);

    /**
     * message/stream: calls {@code onResult} with each JSON-RPC result from the SSE stream
     * (Message, Task, status-update or artifact-update), in order, on the calling thread.
     */
    void stream(OutgoingMessage message, Consumer<JsonNode> onResult);
}
