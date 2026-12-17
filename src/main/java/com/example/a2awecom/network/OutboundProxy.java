package com.example.a2awecom.network;

import java.io.IOException;
import java.net.Authenticator;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sets the outbound route of a java.net.http client. Each client has its own setting; nothing is
 * shared, so the WeCom proxy never applies to A2A.
 *
 * <ul>
 *   <li>No proxy host: direct connection. The JVM default selector (-Dhttps.proxyHost) is not
 *       used, so behaviour does not depend on how the JVM was started.</li>
 *   <li>Proxy host set: every connection of that client goes through the HTTP proxy.
 *       https:// and ws(s):// use an HTTP CONNECT tunnel; plain http:// sends an absolute-form
 *       request.</li>
 *   <li>DNS: the proxy address is handed to the JDK unresolved and the JDK sends the target host
 *       name to the proxy (CONNECT host:443), so the target is never resolved locally. Needed when
 *       the internal DNS cannot resolve public names such as the WeCom host.</li>
 *   <li>Basic auth: only when a user is set. The JDK disables Basic for CONNECT tunnels by
 *       default; {@link #enableBasicAuthForProxies()} switches it on, unless the operator already
 *       set the system properties with -D.</li>
 * </ul>
 */
public final class OutboundProxy {

    private static final Logger log = LoggerFactory.getLogger(OutboundProxy.class);

    static final String TUNNELING_DISABLED = "jdk.http.auth.tunneling.disabledSchemes";
    static final String PROXYING_DISABLED = "jdk.http.auth.proxying.disabledSchemes";

    private OutboundProxy() {
    }

    /** Proxy host and port, or direct when host is blank. */
    public static HttpClient.Builder configure(HttpClient.Builder b, String host, int port, String user,
                                               String password) {
        b.proxy(selector(host, port));
        if (!blank(host) && !blank(user)) {
            enableBasicAuthForProxies();
            b.authenticator(new ProxyOnlyAuthenticator(user, password));
        }
        return b;
    }

    /** "host:port" or blank (direct). No auth. */
    public static HttpClient.Builder configure(HttpClient.Builder b, String hostPort) {
        if (blank(hostPort)) {
            return configure(b, "", 0, "", "");
        }
        String hp = hostPort.trim();
        int colon = hp.lastIndexOf(':');
        if (colon <= 0 || colon == hp.length() - 1) {
            throw new IllegalArgumentException("proxy must be host:port, got '" + hp + "'");
        }
        String host = hp.substring(0, colon);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        return configure(b, host, Integer.parseInt(hp.substring(colon + 1)), "", "");
    }

    /** Human-readable route for logs, without credentials. */
    public static String describe(String host, int port, String user) {
        if (blank(host)) {
            return "direct";
        }
        return "via HTTP proxy " + host.trim() + ":" + port + (blank(user) ? "" : " (basic auth)");
    }

    public static ProxySelector selector(String host, int port) {
        if (blank(host)) {
            return new Selector(null);
        }
        return new Selector(InetSocketAddress.createUnresolved(host.trim(), port));
    }

    /**
     * Allows Basic proxy auth for CONNECT tunnels and plain proxying. Must run before the first
     * java.net.http client sends a request, because the JDK reads these properties once. An
     * explicit -D value is left alone.
     */
    public static void enableBasicAuthForProxies() {
        for (String key : List.of(TUNNELING_DISABLED, PROXYING_DISABLED)) {
            if (System.getProperty(key) == null) {
                System.setProperty(key, "");
            }
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    static final class Selector extends ProxySelector {
        private final InetSocketAddress proxy;

        Selector(InetSocketAddress proxy) {
            this.proxy = proxy;
        }

        @Override
        public List<Proxy> select(URI uri) {
            return proxy == null ? List.of(Proxy.NO_PROXY) : List.of(new Proxy(Proxy.Type.HTTP, proxy));
        }

        @Override
        public void connectFailed(URI uri, SocketAddress sa, IOException ioe) {
            log.warn("proxy connect failed for {} via {}: {}", uri.getHost(), sa, ioe.toString());
        }
    }

    /** Answers only proxy challenges, never a target server's 401. */
    static final class ProxyOnlyAuthenticator extends Authenticator {
        private final String user;
        private final char[] password;

        ProxyOnlyAuthenticator(String user, String password) {
            this.user = user;
            this.password = password == null ? new char[0] : password.toCharArray();
        }

        @Override
        protected PasswordAuthentication getPasswordAuthentication() {
            if (getRequestorType() != RequestorType.PROXY) {
                return null;
            }
            return new PasswordAuthentication(user, password.clone());
        }
    }
}
