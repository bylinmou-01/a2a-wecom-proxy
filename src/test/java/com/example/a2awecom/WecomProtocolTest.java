package com.example.a2awecom;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import com.example.a2awecom.wecom.WecomProtocol;
import com.fasterxml.jackson.databind.ObjectMapper;

class WecomProtocolTest {

    @Test
    void truncatesOnUtf8Boundary() {
        String longText = "權".repeat(10_000); // 30000 bytes
        String t = WecomProtocol.truncateUtf8(longText);
        assertThat(t.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(WecomProtocol.STREAM_MAX_BYTES);
        assertThat(t).endsWith("（內容過長，已截斷）").doesNotContain("\uFFFD");
    }

    @Test
    void extractsTextWithQuoteAndStripsMentions() throws Exception {
        var body = new ObjectMapper().readTree("{\"msgtype\":\"text\",\"text\":{\"content\":\"@Bot 你好\"},"
                + "\"quote\":{\"msgtype\":\"text\",\"text\":{\"content\":\"上一句\"}}}");
        assertThat(WecomProtocol.extractText(body)).isEqualTo("> 上一句\n@Bot 你好");
        assertThat(WecomProtocol.stripLeadingMentions("@Bot @Other 你好")).isEqualTo("你好");
    }
}
