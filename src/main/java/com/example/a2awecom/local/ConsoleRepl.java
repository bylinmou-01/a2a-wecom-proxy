package com.example.a2awecom.local;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.example.a2awecom.agent.ChatRequest;
import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.reply.CollectingReplySink;
import com.example.a2awecom.reply.ReplyPipeline;

/**
 * REPL=true: chat in the terminal. Commands: /user NAME (switch user), /sessions, /quit.
 * Typing a reset command (e.g. 重新開始) clears the current user's mapping.
 */
@Component
@ConditionalOnProperty(prefix = "proxy.repl", name = "enabled", havingValue = "true")
public class ConsoleRepl implements CommandLineRunner {

    private final ReplyPipeline pipeline;
    private final ProxyProperties props;

    public ConsoleRepl(ReplyPipeline pipeline, ProxyProperties props) {
        this.pipeline = pipeline;
        this.props = props;
    }

    @Override
    public void run(String... args) throws Exception {
        String user = props.getRepl().getUser();
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        System.out.println("REPL: /user NAME to switch user, /sessions, /quit");
        while (true) {
            System.out.print("[" + user + "] > ");
            System.out.flush();
            String line = in.readLine();
            if (line == null || line.strip().equals("/quit")) {
                return;
            }
            line = line.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (line.startsWith("/user ")) {
                user = line.substring(6).strip();
                continue;
            }
            if (line.equals("/sessions")) {
                pipeline.invoker().store().all().forEach(s -> System.out.println("  " + s));
                continue;
            }
            ReplyPipeline.Result r = pipeline.handle(ChatRequest.local(user, line), new CollectingReplySink(), null);
            System.out.println(r.shownText());
            System.out.println("  (context=" + r.reply().contextId() + " task=" + r.reply().taskId()
                    + " state=" + r.reply().state() + " guard=" + r.guardDecision() + " "
                    + r.reply().elapsedMs() + "ms)");
        }
    }
}
