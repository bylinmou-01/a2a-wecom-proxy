package com.example.a2awecom;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.a2awecom.a2a.SseReader;

class SseReaderTest {

    @Test
    void joinsMultiLineDataAndSkipsComments() {
        List<String> lines = List.of(": keep-alive", "data: {\"a\":", "data: 1}", "", "event: x", "data: {\"b\":2}", "");
        List<String> out = new ArrayList<>();
        SseReader.read(lines.iterator(), out::add);
        assertThat(out).containsExactly("{\"a\":\n1}", "{\"b\":2}");
    }

    @Test
    void flushesLastEventWithoutTrailingBlankLine() {
        List<String> out = new ArrayList<>();
        SseReader.read(List.of("data:{\"c\":3}").iterator(), out::add);
        assertThat(out).containsExactly("{\"c\":3}");
    }
}
