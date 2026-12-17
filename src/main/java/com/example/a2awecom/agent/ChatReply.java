package com.example.a2awecom.agent;

/** Result of one turn, for any channel. {@code error} is null on success. */
public record ChatReply(String text, String sessionKey, String contextId, String taskId, String state,
                        boolean reset, String error, long elapsedMs) {
}
