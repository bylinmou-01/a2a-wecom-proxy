package com.example.a2awecom.agent;

import java.util.function.Consumer;

import com.example.a2awecom.session.SessionStore;

/**
 * Seam between message handling and "what answers the user". This phase has one implementation,
 * {@link PassthroughAgentInvoker} (text goes straight to the A2A agent). Later implementations
 * could route between several agents, add pre-processing, or call an LLM via Spring AI /
 * LangChain4j, without touching the WeCom side.
 */
public interface AgentInvoker {

    /**
     * Run one turn and block until it finishes.
     *
     * @param onUpdate nullable; receives the full reply text so far each time it changes
     */
    ChatReply invoke(ChatRequest request, Consumer<String> onUpdate);

    /** Session key used for this request (also the per-user lock key). */
    String sessionKey(ChatRequest request);

    /** True if the text is a reset command such as "重新開始". */
    boolean isReset(String text);

    SessionStore store();
}
