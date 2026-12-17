package com.example.a2awecom.network;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Tiny HTTP proxy for tests. Handles CONNECT tunnels and absolute-form requests, records every
 * request line it sees, and sends all traffic to 127.0.0.1 on the requested port, whatever the
 * host name. So a client that asks for an unresolvable name like wecom.proxy-test.invalid only
 * works if it lets the proxy do the DNS lookup. Optionally demands Basic auth (407).
 */
public final class TestHttpProxy implements AutoCloseable {

    private final ServerSocket server;
    private final String expectedAuth;
    private final List<String> seen = new ArrayList<>();
    private volatile boolean closed;

    public TestHttpProxy(String user, String password) throws IOException {
        this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        this.expectedAuth = user == null ? null
                : "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        Thread t = new Thread(this::acceptLoop, "test-proxy");
        t.setDaemon(true);
        t.start();
    }

    public int port() {
        return server.getLocalPort();
    }

    /** Request lines that passed auth, e.g. "CONNECT host:443" or "POST http://host/path". */
    public synchronized List<String> seen() {
        return new ArrayList<>(seen);
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket s = server.accept();
                Thread t = new Thread(() -> handle(s), "test-proxy-conn");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private void handle(Socket client) {
        try (client) {
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            byte[] head = readHead(in);
            if (head == null) {
                return;
            }
            String text = new String(head, StandardCharsets.ISO_8859_1);
            String[] lines = text.split("\r\n");
            String[] req = lines[0].split(" ");
            String auth = null;
            for (String l : lines) {
                if (l.toLowerCase(Locale.ROOT).startsWith("proxy-authorization:")) {
                    auth = l.substring(l.indexOf(':') + 1).trim();
                }
            }
            if (expectedAuth != null && !expectedAuth.equals(auth)) {
                out.write(("HTTP/1.1 407 Proxy Authentication Required\r\n"
                        + "Proxy-Authenticate: Basic realm=\"test\"\r\n"
                        + "Content-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                return;
            }
            synchronized (this) {
                seen.add(req[0] + " " + req[1]);
            }
            int port;
            if (req[0].equals("CONNECT")) {
                port = Integer.parseInt(req[1].substring(req[1].lastIndexOf(':') + 1));
            } else {
                URI u = URI.create(req[1]);
                port = u.getPort() == -1 ? 80 : u.getPort();
            }
            try (Socket upstream = new Socket(InetAddress.getLoopbackAddress(), port)) {
                if (req[0].equals("CONNECT")) {
                    out.write("HTTP/1.1 200 Connection established\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                } else {
                    upstream.getOutputStream().write(head);
                    upstream.getOutputStream().flush();
                }
                Thread up = new Thread(() -> pipe(in, upstreamOut(upstream)), "test-proxy-up");
                up.setDaemon(true);
                up.start();
                pipe(upstream.getInputStream(), out);
            }
        } catch (IOException ignored) {
            // connection closed
        }
    }

    private static OutputStream upstreamOut(Socket s) {
        try {
            return s.getOutputStream();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void pipe(InputStream in, OutputStream out) {
        byte[] buf = new byte[8192];
        try {
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
            // other side closed
        }
    }

    private static byte[] readHead(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int state = 0;
        int c;
        while ((c = in.read()) >= 0) {
            b.write(c);
            state = (c == '\r' && (state == 0 || state == 2)) ? state + 1
                    : (c == '\n' && (state == 1 || state == 3)) ? state + 1 : 0;
            if (state == 4) {
                return b.toByteArray();
            }
        }
        return null;
    }

    @Override
    public void close() throws IOException {
        closed = true;
        server.close();
    }
}
