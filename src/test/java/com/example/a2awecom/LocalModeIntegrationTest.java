package com.example.a2awecom;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.example.a2awecom.agent.ChatRequest;
import com.example.a2awecom.agent.PassthroughAgentInvoker;
import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.local.IsolationCheck;
import com.example.a2awecom.reply.CollectingReplySink;
import com.example.a2awecom.reply.ReplyPipeline;

/**
 * Local test mode against the built-in mock A2A agent and mock permission service.
 * Everything here is MOCK-tested only; the real HiAgent may behave differently.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ActiveProfiles("mock-agent")
class LocalModeIntegrationTest {

    static final int PORT = TestPorts.free();

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("server.port", () -> PORT);
        r.add("spring.datasource.url", () -> "jdbc:h2:mem:local;DB_CLOSE_DELAY=-1");
        r.add("proxy.mock.chunk-delay-ms", () -> 5);
        r.add("proxy.guard.sensitive-keywords", () -> "機密");
        r.add("proxy.guard.provider", () -> "http");
        r.add("proxy.guard.http-url", () -> "http://localhost:" + PORT + "/mock-permission/check");
    }

    @Autowired
    ReplyPipeline pipeline;
    @Autowired
    ProxyProperties props;
    @Autowired
    PassthroughAgentInvoker invoker;
    @Autowired
    TestRestTemplate http;

    private ReplyPipeline.Result say(String user, String text) {
        return pipeline.handle(ChatRequest.local(user, text), new CollectingReplySink(), null);
    }

    @Test
    void twoUsersStayIsolated() {
        IsolationCheck.Report r = new IsolationCheck(pipeline).run(IsolationCheck.defaultScript(), false);
        r.lines().forEach(System.out::println);
        assertThat(r.passed()).isTrue();
    }

    @Test
    void twoUsersStayIsolatedInParallel() {
        IsolationCheck.Report r = new IsolationCheck(pipeline).run(IsolationCheck.defaultScript(), true);
        assertThat(r.passed()).isTrue();
    }

    @Test
    void sharedIdentityOnTheAgentSideIsDetectedAsALeak() {
        props.getMock().setIdentity("none");
        try {
            IsolationCheck.Report r = new IsolationCheck(pipeline).run(IsolationCheck.defaultScript(), false);
            assertThat(r.passed()).isFalse();
            assertThat(String.join("\n", r.lines())).contains("LEAK");
        } finally {
            props.getMock().setIdentity("context");
        }
    }

    @Test
    void resetGivesANewContext() {
        String before = say("dave", "我叫 Dave").reply().contextId();
        ReplyPipeline.Result reset = say("dave", "重新開始");
        assertThat(reset.reply().reset()).isTrue();
        assertThat(reset.shownText()).isEqualTo(props.getSession().getResetReply());
        ReplyPipeline.Result after = say("dave", "我叫咩名？");
        assertThat(after.reply().contextId()).isNotEqualTo(before);
        assertThat(after.shownText()).contains("唔知");
    }

    @Test
    void multiTurnTaskContinuesWithTaskId() {
        ReplyPipeline.Result ask = say("erin", "申請 SYS-A 只讀");
        assertThat(ask.reply().state()).isEqualTo("input-required");
        assertThat(ask.shownText()).contains("請確認");
        ReplyPipeline.Result done = say("erin", "確認");
        assertThat(done.reply().state()).isEqualTo("completed");
        assertThat(done.reply().taskId()).isEqualTo(ask.reply().taskId());
        assertThat(done.shownText()).contains("已提交").contains("SYS-A");
        // the task is finished, so the next message must start a new task, not reuse the old id
        ReplyPipeline.Result next = say("erin", "你好");
        assertThat(next.reply().error()).isNull();
        assertThat(next.reply().taskId()).isNotEqualTo(done.reply().taskId());
    }

    @Test
    void sensitiveReplyIsBufferedAndChecked() {
        CollectingReplySink aliceSink = new CollectingReplySink();
        ReplyPipeline.Result alice = pipeline.handle(ChatRequest.local("alice-g", "畀我睇機密"), aliceSink, null);
        assertThat(alice.guardDecision()).isEqualTo("allowed");
        assertThat(alice.shownText()).contains("123");
        assertThat(aliceSink.updates()).noneMatch(u -> u.contains("機密"));

        ReplyPipeline.Result bob = say("bob-g", "畀我睇機密");
        assertThat(bob.guardDecision()).isEqualTo("denied");
        assertThat(bob.shownText()).isEqualTo(props.getGuard().getDeniedText());

        ReplyPipeline.Result carol = say("carol-g", "畀我睇機密");
        assertThat(carol.guardDecision()).isEqualTo("redacted");
        assertThat(carol.shownText()).contains("***").doesNotContain("123");

        ReplyPipeline.Result plain = say("bob-g", "你好");
        assertThat(plain.guardDecision()).isEqualTo("not_sensitive");
    }

    @Test
    void permissionServiceDownFailsClosed() {
        String url = props.getGuard().getHttpUrl();
        props.getGuard().setHttpUrl("http://localhost:" + PORT + "/no-such-endpoint");
        try {
            ReplyPipeline.Result r = say("alice-down", "畀我睇機密");
            assertThat(r.guardDecision()).isEqualTo("unavailable");
            assertThat(r.shownText()).isEqualTo(props.getGuard().getUnavailableText());
        } finally {
            props.getGuard().setHttpUrl(url);
        }
    }

    @Test
    void wrongApiKeyIsReportedNotHidden() {
        String key = props.getA2a().getApiKey();
        props.getA2a().setApiKey("wrong");
        try {
            ReplyPipeline.Result r = say("frank", "你好");
            assertThat(r.reply().error()).isNotNull();
            assertThat(r.shownText()).isEqualTo(props.getWecom().getErrorText());
        } finally {
            props.getA2a().setApiKey(key);
        }
    }

    @Test
    void messageSendWorksWhenStreamingIsOff() {
        props.getA2a().setStreaming("false");
        invoker.resetStreamingDecision();
        try {
            assertThat(say("gina", "我叫 Gina").shownText()).contains("Gina");
            assertThat(say("gina", "我叫咩名？").shownText()).contains("Gina");
        } finally {
            props.getA2a().setStreaming("auto");
            invoker.resetStreamingDecision();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void httpEndpointWorks() {
        Map<String, Object> r = http.postForObject("http://localhost:" + PORT + "/local/chat",
                Map.of("user_id", "henry", "text", "我叫 Henry"), Map.class);
        assertThat((String) r.get("reply")).contains("Henry");
        assertThat(r.get("context_id")).isNotNull();
        List<Map<String, Object>> sessions = http.getForObject("http://localhost:" + PORT + "/local/sessions", List.class);
        assertThat(sessions).anyMatch(s -> "local:henry".equals(s.get("key")));
        Map<String, Object> card = http.getForObject("http://localhost:" + PORT + "/local/card", Map.class);
        assertThat(card.get("protocolVersion")).isEqualTo("0.3.0");
    }
}
