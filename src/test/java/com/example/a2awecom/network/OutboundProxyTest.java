package com.example.a2awecom.network;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;

import org.junit.jupiter.api.Test;

class OutboundProxyTest {

    @Test
    void blankHostMeansDirectEvenIfTheJvmHasProxyProperties() {
        assertThat(OutboundProxy.selector("", 8080).select(URI.create("wss://openws.work.weixin.qq.com")))
                .containsExactly(Proxy.NO_PROXY);
        HttpClient c = OutboundProxy.configure(HttpClient.newBuilder(), "").build();
        assertThat(c.proxy()).isPresent();
        assertThat(c.proxy().get().select(URI.create("https://example.com"))).containsExactly(Proxy.NO_PROXY);
    }

    @Test
    void proxyAddressStaysUnresolvedSoTheProxyDoesDns() {
        List<Proxy> p = OutboundProxy.selector("proxy.example.internal", 8080)
                .select(URI.create("wss://openws.work.weixin.qq.com"));
        assertThat(p).hasSize(1);
        assertThat(p.get(0).type()).isEqualTo(Proxy.Type.HTTP);
        InetSocketAddress a = (InetSocketAddress) p.get(0).address();
        assertThat(a.isUnresolved()).isTrue();
        assertThat(a.getHostString()).isEqualTo("proxy.example.internal");
        assertThat(a.getPort()).isEqualTo(8080);
    }

    @Test
    void hostPortForm() {
        HttpClient c = OutboundProxy.configure(HttpClient.newBuilder(), "other-proxy.example:3128").build();
        Proxy p = c.proxy().get().select(URI.create("https://a.example")).get(0);
        assertThat(((InetSocketAddress) p.address()).getHostString()).isEqualTo("other-proxy.example");
        assertThat(((InetSocketAddress) p.address()).getPort()).isEqualTo(3128);
        assertThatThrownBy(() -> OutboundProxy.configure(HttpClient.newBuilder(), "no-port"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void describeHidesCredentials() {
        assertThat(OutboundProxy.describe("", 8080, "")).isEqualTo("direct");
        assertThat(OutboundProxy.describe("proxy.example.internal", 8080, "u"))
                .isEqualTo("via HTTP proxy proxy.example.internal:8080 (basic auth)");
    }
}
