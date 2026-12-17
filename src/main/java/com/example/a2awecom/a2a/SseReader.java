package com.example.a2awecom.a2a;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Minimal Server-Sent Events parser: yields the {@code data} field of each event.
 * Multi-line data is joined with "\n"; comments (":") and other fields are ignored.
 * Input is lines without terminators (HttpResponse.BodyHandlers.ofLines() already splits
 * on \n, \r\n and \r).
 */
public final class SseReader {

    private SseReader() {
    }

    public static void read(Iterator<String> lines, Consumer<String> onData) {
        List<String> data = new ArrayList<>();
        while (lines.hasNext()) {
            String line = lines.next();
            if (line.isEmpty()) {
                if (!data.isEmpty()) {
                    onData.accept(String.join("\n", data));
                    data.clear();
                }
                continue;
            }
            if (line.startsWith(":")) {
                continue;
            }
            int colon = line.indexOf(':');
            String field = colon < 0 ? line : line.substring(0, colon);
            String value = colon < 0 ? "" : line.substring(colon + 1);
            if (value.startsWith(" ")) {
                value = value.substring(1);
            }
            if ("data".equals(field)) {
                data.add(value);
            }
        }
        if (!data.isEmpty()) {
            onData.accept(String.join("\n", data));
        }
    }
}
