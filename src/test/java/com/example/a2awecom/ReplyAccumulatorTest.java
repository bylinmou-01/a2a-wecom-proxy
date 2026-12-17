package com.example.a2awecom;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.example.a2awecom.a2a.ReplyAccumulator;
import com.fasterxml.jackson.databind.ObjectMapper;

class ReplyAccumulatorTest {

    private final ObjectMapper m = new ObjectMapper();

    private void feed(ReplyAccumulator acc, String json) throws Exception {
        acc.feed(m.readTree(json));
    }

    @Test
    void appendsArtifactChunksAndTracksState() throws Exception {
        ReplyAccumulator acc = new ReplyAccumulator();
        feed(acc, "{\"kind\":\"status-update\",\"taskId\":\"t1\",\"contextId\":\"c1\",\"status\":{\"state\":\"working\"},\"final\":false}");
        feed(acc, "{\"kind\":\"artifact-update\",\"taskId\":\"t1\",\"contextId\":\"c1\",\"append\":false,\"artifact\":{\"artifactId\":\"a\",\"parts\":[{\"kind\":\"text\",\"text\":\"你好\"}]}}");
        feed(acc, "{\"kind\":\"artifact-update\",\"taskId\":\"t1\",\"contextId\":\"c1\",\"append\":true,\"artifact\":{\"artifactId\":\"a\",\"parts\":[{\"kind\":\"text\",\"text\":\"，世界\"}]}}");
        feed(acc, "{\"kind\":\"status-update\",\"taskId\":\"t1\",\"contextId\":\"c1\",\"status\":{\"state\":\"completed\"},\"final\":true}");
        assertThat(acc.text()).isEqualTo("你好，世界");
        assertThat(acc.taskId()).isEqualTo("t1");
        assertThat(acc.contextId()).isEqualTo("c1");
        assertThat(acc.state()).isEqualTo("completed");
        assertThat(acc.finished()).isTrue();
    }

    @Test
    void readsTaskResultFromMessageSend() throws Exception {
        ReplyAccumulator acc = new ReplyAccumulator();
        feed(acc, "{\"kind\":\"task\",\"id\":\"t2\",\"contextId\":\"c2\",\"status\":{\"state\":\"input-required\","
                + "\"message\":{\"kind\":\"message\",\"role\":\"agent\",\"parts\":[{\"kind\":\"text\",\"text\":\"請確認\"}]}}}");
        assertThat(acc.text()).isEqualTo("請確認");
        assertThat(acc.state()).isEqualTo("input-required");
        assertThat(ReplyAccumulator.INTERRUPTED).contains(acc.state());
    }

    @Test
    void cumulativeMessagesReplaceInsteadOfDuplicating() throws Exception {
        ReplyAccumulator acc = new ReplyAccumulator();
        feed(acc, "{\"kind\":\"message\",\"role\":\"agent\",\"parts\":[{\"kind\":\"text\",\"text\":\"12\"}]}");
        feed(acc, "{\"kind\":\"message\",\"role\":\"agent\",\"parts\":[{\"kind\":\"text\",\"text\":\"123\"}]}");
        assertThat(acc.text()).isEqualTo("123");
    }
}
