package com.example.a2awecom.network;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ProxyAuthEnvironmentPostProcessorTest {

    @Test
    void enablesBasicForTunnelsOnlyWhenWecomProxyHasAUser() {
        String t = System.getProperty(OutboundProxy.TUNNELING_DISABLED);
        String p = System.getProperty(OutboundProxy.PROXYING_DISABLED);
        try {
            System.clearProperty(OutboundProxy.TUNNELING_DISABLED);
            System.clearProperty(OutboundProxy.PROXYING_DISABLED);
            ProxyAuthEnvironmentPostProcessor epp = new ProxyAuthEnvironmentPostProcessor();

            epp.postProcessEnvironment(new MockEnvironment().withProperty("proxy.wecom.proxy-host", "proxy.example.internal"), null);
            assertThat(System.getProperty(OutboundProxy.TUNNELING_DISABLED)).isNull();

            epp.postProcessEnvironment(new MockEnvironment()
                    .withProperty("proxy.wecom.proxy-host", "proxy.example.internal")
                    .withProperty("proxy.wecom.proxy-user", "u"), null);
            assertThat(System.getProperty(OutboundProxy.TUNNELING_DISABLED)).isEmpty();
            assertThat(System.getProperty(OutboundProxy.PROXYING_DISABLED)).isEmpty();
        } finally {
            restore(OutboundProxy.TUNNELING_DISABLED, t);
            restore(OutboundProxy.PROXYING_DISABLED, p);
        }
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
