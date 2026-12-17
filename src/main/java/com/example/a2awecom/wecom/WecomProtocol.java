package com.example.a2awecom.wecom;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * WeCom smart bot (智能機器人) long-connection wire format.
 *
 * <p>Source: the MIT-licensed official Node SDK {@code @wecom/aibot-node-sdk} 1.0.7 and its
 * Python port {@code wecom-aibot-python-sdk} 1.0.2 (read, not copied), and the WeCom developer
 * doc on stream replies: content is a full snapshot that REPLACES the previous one, at most
 * 20480 bytes of UTF-8. There is no official Java SDK, hence this class.
 *
 * <pre>
 * every frame: {"cmd": "...", "headers": {"req_id": "..."}, "body": {...}}
 * acks from WeCom: no cmd, same req_id, plus errcode / errmsg
 *
 * client -> WeCom
 *   aibot_subscribe            body {bot_id, secret}            first frame after connect
 *   ping                       no body, every ~30s
 *   aibot_respond_msg          reply; req_id = the callback's req_id
 *   aibot_respond_welcome_msg  reply to enter_chat within 5s
 *   aibot_send_msg             proactive push, body {chatid, msgtype, ...}
 * WeCom -> client
 *   aibot_msg_callback         body {msgid, aibotid, chatid?, chattype, from{userid}, msgtype, text{content}, ...}
 *   aibot_event_callback       body {..., event{eventtype: enter_chat | template_card_event | feedback_event}}
 * </pre>
 */
public final class WecomProtocol {

    public static final String CMD_SUBSCRIBE = "aibot_subscribe";
    public static final String CMD_PING = "ping";
    public static final String CMD_RESPOND = "aibot_respond_msg";
    public static final String CMD_RESPOND_WELCOME = "aibot_respond_welcome_msg";
    public static final String CMD_SEND = "aibot_send_msg";
    public static final String CMD_MSG_CALLBACK = "aibot_msg_callback";
    public static final String CMD_EVENT_CALLBACK = "aibot_event_callback";
    public static final int STREAM_MAX_BYTES = 20480;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern LEADING_MENTIONS = Pattern.compile("^(@\\S+\\s+)+");

    private WecomProtocol() {
    }

    /** Same shape as the official SDK: {prefix}_{millis}_{8 hex}. */
    public static String reqId(String prefix) {
        byte[] b = new byte[4];
        RANDOM.nextBytes(b);
        return prefix + "_" + System.currentTimeMillis() + "_" + HexFormat.of().formatHex(b);
    }

    public static ObjectNode frame(ObjectMapper m, String cmd, String reqId, JsonNode body) {
        ObjectNode f = m.createObjectNode();
        f.put("cmd", cmd);
        f.putObject("headers").put("req_id", reqId);
        if (body != null) {
            f.set("body", body);
        }
        return f;
    }

    public static ObjectNode subscribe(ObjectMapper m, String botId, String secret) {
        ObjectNode body = m.createObjectNode().put("bot_id", botId).put("secret", secret);
        return frame(m, CMD_SUBSCRIBE, reqId(CMD_SUBSCRIBE), body);
    }

    public static ObjectNode ping(ObjectMapper m) {
        return frame(m, CMD_PING, reqId(CMD_PING), null);
    }

    public static ObjectNode streamBody(ObjectMapper m, String streamId, String content, boolean finish) {
        ObjectNode body = m.createObjectNode().put("msgtype", "stream");
        body.putObject("stream").put("id", streamId).put("finish", finish).put("content", truncateUtf8(content));
        return body;
    }

    public static ObjectNode textBody(ObjectMapper m, String content) {
        ObjectNode body = m.createObjectNode().put("msgtype", "text");
        body.putObject("text").put("content", content);
        return body;
    }

    public static String truncateUtf8(String text) {
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        if (raw.length <= STREAM_MAX_BYTES) {
            return text;
        }
        String suffix = "\n…（內容過長，已截斷）";
        int budget = STREAM_MAX_BYTES - suffix.getBytes(StandardCharsets.UTF_8).length;
        // step back to a UTF-8 character boundary
        while (budget > 0 && (raw[budget] & 0xC0) == 0x80) {
            budget--;
        }
        return new String(raw, 0, budget, StandardCharsets.UTF_8) + suffix;
    }

    /**
     * Text of an incoming message: text.content, voice.content (WeCom already transcribes voice),
     * or the text items of a mixed message. A quoted text message is prefixed with "> ".
     */
    public static String extractText(JsonNode body) {
        String type = body.path("msgtype").asText("");
        String text = switch (type) {
            case "text" -> body.path("text").path("content").asText("");
            case "voice" -> body.path("voice").path("content").asText("");
            case "mixed" -> {
                StringBuilder sb = new StringBuilder();
                for (JsonNode item : body.path("mixed").path("msg_item")) {
                    if ("text".equals(item.path("msgtype").asText())) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(item.path("text").path("content").asText(""));
                    }
                }
                yield sb.toString();
            }
            default -> "";
        };
        JsonNode quote = body.path("quote");
        if ("text".equals(quote.path("msgtype").asText())) {
            String q = quote.path("text").path("content").asText("");
            if (!q.isBlank()) {
                text = "> " + q + "\n" + text;
            }
        }
        return text.strip();
    }

    /** In group chats the text may start with "@BotName "; strip leading mentions. */
    public static String stripLeadingMentions(String text) {
        return LEADING_MENTIONS.matcher(text).replaceFirst("").strip();
    }
}
