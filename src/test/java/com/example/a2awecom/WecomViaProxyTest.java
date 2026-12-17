package com.example.a2awecom;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.example.a2awecom.network.TestHttpProxy;

/**
 * WeCom WebSocket through an HTTP CONNECT proxy that asks for Basic auth, while A2A goes direct.
 *
 * <p>The WeCom URL uses a host name that cannot be resolved (.invalid). The test proxy sends every
 * tunnel to 127.0.0.1, so the connection only works if the client hands the host name to the
 * proxy and never resolves it itself, which is the situation on an intranet whose DNS does not
 * know the WeCom host. MOCK-tested only: the real corporate proxy is not involved.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
@ActiveProfiles({"mock-agent", "mock-wecom"})
class WecomViaProxyTest {

    static final int PORT = TestPorts.free();
    static final String WECOM_HOST = "wecom.proxy-test.invalid";
    static final TestHttpProxy PROXY = start();

    private static TestHttpProxy start() {
        try {
            return new TestHttpProxy("proxy-user", "proxy-pass");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("server.port", () -> PORT);
        r.add("spring.datasource.url", () -> "jdbc:h2:mem:viaproxy;DB_CLOSE_DELAY=-1");
        r.add("proxy.mock.chunk-delay-ms", () -> 5);
        r.add("proxy.wecom.enabled", () -> true);
        r.add("proxy.wecom.ws-url", () -> "ws://" + WECOM_HOST + ":" + PORT + "/mock-wecom");
        r.add("proxy.wecom.bot-id", () -> "mock-bot");
        r.add("proxy.wecom.bot-secret", () -> "mock-secret");
        r.add("proxy.wecom.stream-update-interval-seconds", () -> 0);
        r.add("proxy.wecom.proxy-host", () -> "localhost");
        r.add("proxy.wecom.proxy-port", PROXY::port);
        r.add("proxy.wecom.proxy-user", () -> "proxy-user");
        r.add("proxy.wecom.proxy-password", () -> "proxy-pass");
    }

    @AfterAll
    static void stopProxy() throws IOException {
        PROXY.close();
    }

    @Autowired
    TestRestTemplate http;

    @Test
    @SuppressWarnings("unchecked")
    void wecomTunnelsThroughProxyWithHostNameAndA2aGoesDirect() throws Exception {
        boolean subscribed = false;
        for (int i = 0; i < 150 && !subscribed; i++) {
            Map<String, Object> s = http.getForObject("http://localhost:" + PORT + "/mock-wecom/status", Map.class);
            subscribed = Boolean.TRUE.equals(s.get("subscribed"));
            if (!subscribed) {
                Thread.sleep(100);
            }
        }
        assertThat(subscribed).as("subscribed to mock WeCom through the proxy").isTrue();

        Map<String, Object> r = http.postForObject("http://localhost:" + PORT + "/mock-wecom/push",
                Map.of("user_id", "wx-proxy", "text", "我叫 Pat"), Map.class);
        assertThat((String) r.get("final")).contains("Pat");

        List<String> seen = PROXY.seen();
        // tunnel opened with the unresolved host name, after Basic auth was accepted
        assertThat(seen).contains("CONNECT " + WECOM_HOST + ":" + PORT);
        // the A2A calls to the mock agent never touched the proxy
        assertThat(seen).allMatch(l -> l.startsWith("CONNECT " + WECOM_HOST));
    }
}
