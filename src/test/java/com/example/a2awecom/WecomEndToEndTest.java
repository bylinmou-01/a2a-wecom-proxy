package com.example.a2awecom;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.session.SessionStore;

/**
 * Full path with the WeCom side switched on: mock WeCom server <-> WecomWsClient ->
 * MessageDispatcher -> ReplyPipeline -> mock A2A agent -> StreamReplyPublisher -> mock WeCom.
 * Uses the JDBC session store (H2 in memory). MOCK-tested only: the frame format comes from the
 * official WeCom SDKs, not from a real WeCom server.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ActiveProfiles({"mock-agent", "mock-wecom"})
class WecomEndToEndTest {

    static final int PORT = TestPorts.free();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("server.port", () -> PORT);
        r.add("spring.datasource.url", () -> "jdbc:h2:mem:wecom;DB_CLOSE_DELAY=-1");
        r.add("proxy.session.store", () -> "jdbc");
        r.add("proxy.mock.chunk-delay-ms", () -> 20);
        r.add("proxy.wecom.enabled", () -> true);
        r.add("proxy.wecom.ws-url", () -> "ws://localhost:" + PORT + "/mock-wecom");
        r.add("proxy.wecom.bot-id", () -> "mock-bot");
        r.add("proxy.wecom.bot-secret", () -> "mock-secret");
        r.add("proxy.wecom.stream-update-interval-seconds", () -> 0);
    }

    @Autowired
    TestRestTemplate http;
    @Autowired
    ProxyProperties props;
    @Autowired
    SessionStore store;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void waitForSubscribe() throws Exception {
        for (int i = 0; i < 100; i++) {
            Map<String, Object> s = http.getForObject(url("/mock-wecom/status"), Map.class);
            if (Boolean.TRUE.equals(s.get("subscribed"))) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("proxy never subscribed to mock WeCom");
    }

    private String url(String path) {
        return "http://localhost:" + PORT + path;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> push(Map<String, String> body) {
        return http.postForObject(url("/mock-wecom/push"), body, Map.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamsReplyAndKeepsUsersApart() {
        push(Map.of("user_id", "wx-alice", "text", "我叫 Alice"));
        push(Map.of("user_id", "wx-bob", "text", "我叫 Bob"));
        Map<String, Object> a = push(Map.of("user_id", "wx-alice", "text", "我叫咩名？"));
        Map<String, Object> b = push(Map.of("user_id", "wx-bob", "text", "我叫咩名？"));

        assertThat((String) a.get("final")).contains("Alice").doesNotContain("Bob");
        assertThat((String) b.get("final")).contains("Bob").doesNotContain("Alice");

        List<String> frames = (List<String>) a.get("frames");
        assertThat(frames.get(0)).isEqualTo(props.getWecom().getThinkingText());
        assertThat(frames.size()).isGreaterThanOrEqualTo(2);

        assertThat(store.get("wecom:wx-alice")).isPresent();
        assertThat(store.get("wecom:wx-alice").get().contextId())
                .isNotEqualTo(store.get("wecom:wx-bob").get().contextId());
    }

    @Test
    @SuppressWarnings("unchecked")
    void duplicateMsgidIsAnsweredOnce() {
        Map<String, Object> first = push(Map.of("user_id", "wx-carl", "text", "你好", "msgid", "dup-1"));
        assertThat(first.get("final")).isNotNull();
        Map<String, Object> second = push(Map.of("user_id", "wx-carl", "text", "你好", "msgid", "dup-1",
                "wait_ms", "1500"));
        assertThat(second.get("final")).isNull();
        assertThat((List<String>) second.get("frames")).isEmpty();
    }

    @Test
    void groupMessageStripsMention() {
        Map<String, Object> r = push(Map.of("user_id", "wx-dora", "text", "@Bot 我叫 Dora",
                "chat_type", "group", "chat_id", "g1"));
        assertThat((String) r.get("final")).contains("Dora").doesNotContain("@Bot");
    }

    @Test
    void resetWorksOverWecom() {
        push(Map.of("user_id", "wx-ed", "text", "我叫 Ed"));
        Map<String, Object> reset = push(Map.of("user_id", "wx-ed", "text", "重新開始"));
        assertThat(reset.get("final")).isEqualTo(props.getSession().getResetReply());
        Map<String, Object> ask = push(Map.of("user_id", "wx-ed", "text", "我叫咩名？"));
        assertThat((String) ask.get("final")).contains("唔知");
    }
}
