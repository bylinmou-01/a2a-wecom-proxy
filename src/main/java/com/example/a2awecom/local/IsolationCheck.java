package com.example.a2awecom.local;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.example.a2awecom.agent.ChatRequest;
import com.example.a2awecom.reply.CollectingReplySink;
import com.example.a2awecom.reply.ReplyPipeline;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Two (or more) users talk to the agent; checks that nothing one user said shows up for another
 * and that each user has their own contextId. Used by {@link IsolationRunner} and the tests.
 */
public class IsolationCheck {

    /** One step. expect / expectNot are substrings checked in the shown reply. */
    public record Step(String user, String text, String expect, @JsonProperty("expect_not") String expectNot) {
    }

    public record Report(boolean passed, List<String> lines) {
    }

    /** Default script: each user tells the agent a name, then asks for it back. */
    public static List<Step> defaultScript() {
        return List.of(
                new Step("alice", "重新開始", null, null),
                new Step("bob", "重新開始", null, null),
                new Step("alice", "我叫 Alice", null, null),
                new Step("bob", "我叫 Bob", null, null),
                new Step("alice", "我叫咩名？", "Alice", "Bob"),
                new Step("bob", "我叫咩名？", "Bob", "Alice"));
    }

    private final ReplyPipeline pipeline;

    public IsolationCheck(ReplyPipeline pipeline) {
        this.pipeline = pipeline;
    }

    /**
     * @param parallel run each user's steps on their own thread (order kept within one user)
     */
    public Report run(List<Step> steps, boolean parallel) {
        List<String> lines = new ArrayList<>();
        Map<String, String> contexts = new HashMap<>();
        boolean ok = true;
        if (parallel) {
            Map<String, List<Step>> byUser = new java.util.LinkedHashMap<>();
            steps.forEach(s -> byUser.computeIfAbsent(s.user(), k -> new ArrayList<>()).add(s));
            ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, byUser.size()));
            try {
                List<CompletableFuture<List<Object[]>>> futures = new ArrayList<>();
                for (List<Step> userSteps : byUser.values()) {
                    futures.add(CompletableFuture.supplyAsync(() -> {
                        List<Object[]> out = new ArrayList<>();
                        for (Step s : userSteps) {
                            out.add(new Object[] {s, turn(s)});
                        }
                        return out;
                    }, pool));
                }
                for (CompletableFuture<List<Object[]>> f : futures) {
                    for (Object[] pair : f.join()) {
                        ok &= check((Step) pair[0], (ReplyPipeline.Result) pair[1], contexts, lines);
                    }
                }
            } finally {
                pool.shutdown();
            }
        } else {
            for (Step s : steps) {
                ok &= check(s, turn(s), contexts, lines);
            }
        }
        List<String> distinct = contexts.values().stream().distinct().toList();
        if (contexts.size() > 1 && distinct.size() < contexts.size()) {
            ok = false;
            lines.add("FAIL two users share a contextId: " + contexts);
        }
        lines.add(ok ? "PASS isolation check" : "FAIL isolation check");
        return new Report(ok, lines);
    }

    private ReplyPipeline.Result turn(Step s) {
        return pipeline.handle(ChatRequest.local(s.user(), s.text()), new CollectingReplySink(), null);
    }

    private static boolean check(Step s, ReplyPipeline.Result r, Map<String, String> contexts, List<String> lines) {
        String shown = r.shownText() == null ? "" : r.shownText();
        boolean ok = true;
        StringBuilder why = new StringBuilder();
        if (r.reply().error() != null) {
            ok = false;
            why.append(" error=").append(r.reply().error());
        }
        if (s.expect() != null && !shown.contains(s.expect())) {
            ok = false;
            why.append(" missing '").append(s.expect()).append("'");
        }
        if (s.expectNot() != null && shown.contains(s.expectNot())) {
            ok = false;
            why.append(" LEAK '").append(s.expectNot()).append("'");
        }
        if (r.reply().contextId() != null) {
            contexts.put(s.user(), r.reply().contextId());
        }
        lines.add(String.format("%s [%s] %s -> %s%s", ok ? "ok  " : "FAIL", s.user(), s.text(),
                shown.replace('\n', ' '), why));
        return ok;
    }
}
