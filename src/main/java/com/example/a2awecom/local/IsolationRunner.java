package com.example.a2awecom.local;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

import com.example.a2awecom.config.ProxyProperties;
import com.example.a2awecom.reply.ReplyPipeline;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * ISOLATION_TEST=true: run the two-user script against the configured agent at startup, print
 * the result, and exit 0 (pass) or 1 (fail). ISOLATION_SCRIPT=path/to/script.json overrides the
 * default script (format: examples/isolation-script.json).
 */
@Component
@ConditionalOnProperty(prefix = "proxy.isolation-test", name = "enabled", havingValue = "true")
public class IsolationRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(IsolationRunner.class);

    private final ReplyPipeline pipeline;
    private final ProxyProperties props;
    private final ObjectMapper mapper;
    private final ApplicationContext ctx;

    public IsolationRunner(ReplyPipeline pipeline, ProxyProperties props, ObjectMapper mapper, ApplicationContext ctx) {
        this.pipeline = pipeline;
        this.props = props;
        this.mapper = mapper;
        this.ctx = ctx;
    }

    @Override
    public void run(String... args) throws Exception {
        List<IsolationCheck.Step> steps = IsolationCheck.defaultScript();
        String script = props.getIsolationTest().getScript();
        if (script != null && !script.isBlank()) {
            JsonNode root = mapper.readTree(Files.readString(Path.of(script)));
            steps = mapper.convertValue(root.path("steps"), new TypeReference<List<IsolationCheck.Step>>() { });
        }
        IsolationCheck.Report report = new IsolationCheck(pipeline).run(steps, props.getIsolationTest().isParallel());
        report.lines().forEach(l -> log.info("isolation: {}", l));
        if (props.getIsolationTest().isExitWhenDone()) {
            int code = report.passed() ? 0 : 1;
            System.exit(SpringApplication.exit(ctx, () -> code));
        }
    }
}
