package com.example.a2awecom;

import java.io.IOException;
import java.net.ServerSocket;

final class TestPorts {

    private TestPorts() {
    }

    static int free() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
