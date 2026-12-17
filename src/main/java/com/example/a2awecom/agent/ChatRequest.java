package com.example.a2awecom.agent;

import java.util.Map;

/**
 * One incoming user message, channel independent.
 *
 * @param channel  "wecom", "local", ... (part of the session key)
 * @param userId   stable user id from the channel (WeCom from.userid)
 * @param chatType "single" or "group"
 * @param chatId   group chat id (WeCom chatid), empty for 1:1
 */
public record ChatRequest(String channel, String userId, String text, String chatType, String chatId,
                          Map<String, Object> extraMetadata) {

    public static ChatRequest local(String userId, String text) {
        return new ChatRequest("local", userId, text, "single", "", Map.of());
    }
}
