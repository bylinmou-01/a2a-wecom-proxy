package com.example.a2awecom.guard;

import java.util.List;

/**
 * What the proxy sends to the external permission system for one reply that the detector marked
 * sensitive. Serialized by {@link HttpPermissionProvider} as snake_case JSON; see AGENTS.md
 * "Permission API contract" (a draft until the real endpoint is provided).
 *
 * @param sensitiveTags why the reply was held, e.g. "keyword:salary", "pattern:1"
 */
public record PermissionCheckRequest(String traceId, String channel, String userId, String sessionKey,
                                     String chatType, String chatId, String content, List<String> sensitiveTags) {
}
