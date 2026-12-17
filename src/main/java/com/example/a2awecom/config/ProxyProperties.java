package com.example.a2awecom.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * All settings under the {@code proxy.*} prefix. Defaults live here; application.yml maps
 * environment variables (see .env.example) onto these fields.
 *
 * <p>The object is mutable on purpose: the A2A client and the bridge read it on every call, so
 * tests can point the client at a server that only gets its port after startup.
 */
@ConfigurationProperties(prefix = "proxy")
public class ProxyProperties {

    private final A2a a2a = new A2a();
    private final SessionProps session = new SessionProps();
    private final Wecom wecom = new Wecom();
    private final Mock mock = new Mock();
    private final IsolationTest isolationTest = new IsolationTest();
    private final Repl repl = new Repl();
    private final Ha ha = new Ha();
    private final Guard guard = new Guard();
    private final Observability observability = new Observability();

    public A2a getA2a() { return a2a; }
    public SessionProps getSession() { return session; }
    public Wecom getWecom() { return wecom; }
    public Mock getMock() { return mock; }
    public IsolationTest getIsolationTest() { return isolationTest; }
    public Repl getRepl() { return repl; }
    public Ha getHa() { return ha; }
    public Guard getGuard() { return guard; }
    public Observability getObservability() { return observability; }

    /** Single active instance + hot standby. */
    public static class Ha {
        /** memory (default: this instance is always leader, in-process dedup) | redis */
        private String mode = "memory";
        private String leaderKey = "agent:wecom:leader";
        private int leaderTtlSeconds = 30;
        /** How often a standby instance retries the leader lock. */
        private int standbyRetrySeconds = 5;
        private String idempotencyKeyPrefix = "agent:wecom:msgid:";
        private int idempotencyTtlMinutes = 10;

        public String getMode() { return mode; }
        public void setMode(String v) { this.mode = v; }
        public String getLeaderKey() { return leaderKey; }
        public void setLeaderKey(String v) { this.leaderKey = v; }
        public int getLeaderTtlSeconds() { return leaderTtlSeconds; }
        public void setLeaderTtlSeconds(int v) { this.leaderTtlSeconds = v; }
        public int getStandbyRetrySeconds() { return standbyRetrySeconds; }
        public void setStandbyRetrySeconds(int v) { this.standbyRetrySeconds = v; }
        public String getIdempotencyKeyPrefix() { return idempotencyKeyPrefix; }
        public void setIdempotencyKeyPrefix(String v) { this.idempotencyKeyPrefix = v; }
        public int getIdempotencyTtlMinutes() { return idempotencyTtlMinutes; }
        public void setIdempotencyTtlMinutes(int v) { this.idempotencyTtlMinutes = v; }
    }

    /** ResponsePermissionGuard: sensitive detection -> buffer -> permission check -> filter. */
    public static class Guard {
        private boolean enabled = true;
        /** Plain substrings that mark a reply as sensitive (case-insensitive). */
        private List<String> sensitiveKeywords = new ArrayList<>();
        /** Java regexes that mark a reply as sensitive. */
        private List<String> sensitivePatterns = new ArrayList<>();
        /** allow_all (default) | http */
        private String provider = "allow_all";
        /** HttpPermissionProvider endpoint (POST JSON). Contract in AGENTS.md. */
        private String httpUrl = "";
        private String httpApiKey = "";
        private String httpApiKeyHeader = "Authorization";
        private int httpTimeoutSeconds = 5;
        /** Optional HTTP proxy for the permission service, host:port. Empty (default) = direct. */
        private String httpProxy = "";
        /** If the permission system errors: false = withhold the reply (safe default), true = let it through. */
        private boolean failOpen = false;
        private String deniedText = "抱歉，你暫時冇權限查看呢個回覆嘅內容。";
        private String unavailableText = "權限檢查暫時唔可用，請稍後再試。";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean v) { this.enabled = v; }
        public List<String> getSensitiveKeywords() { return sensitiveKeywords; }
        public void setSensitiveKeywords(List<String> v) { this.sensitiveKeywords = v; }
        public List<String> getSensitivePatterns() { return sensitivePatterns; }
        public void setSensitivePatterns(List<String> v) { this.sensitivePatterns = v; }
        public String getProvider() { return provider; }
        public void setProvider(String v) { this.provider = v; }
        public String getHttpUrl() { return httpUrl; }
        public void setHttpUrl(String v) { this.httpUrl = v; }
        public String getHttpApiKey() { return httpApiKey; }
        public void setHttpApiKey(String v) { this.httpApiKey = v; }
        public String getHttpApiKeyHeader() { return httpApiKeyHeader; }
        public void setHttpApiKeyHeader(String v) { this.httpApiKeyHeader = v; }
        public String getHttpProxy() { return httpProxy; }
        public void setHttpProxy(String v) { this.httpProxy = v; }
        public int getHttpTimeoutSeconds() { return httpTimeoutSeconds; }
        public void setHttpTimeoutSeconds(int v) { this.httpTimeoutSeconds = v; }
        public boolean isFailOpen() { return failOpen; }
        public void setFailOpen(boolean v) { this.failOpen = v; }
        public String getDeniedText() { return deniedText; }
        public void setDeniedText(String v) { this.deniedText = v; }
        public String getUnavailableText() { return unavailableText; }
        public void setUnavailableText(String v) { this.unavailableText = v; }
    }

    public static class Observability {
        /** Put message text into audit log lines. Off by default (only lengths and ids). */
        private boolean auditContent = false;

        public boolean isAuditContent() { return auditContent; }
        public void setAuditContent(boolean v) { this.auditContent = v; }
    }

    public static class A2a {
        /** Agent card URL, e.g. https://host/.../.well-known/agent-card.json */
        private String agentCardUrl = "";
        /** JSON-RPC endpoint. Empty = use the card's "url" field. */
        private String rpcUrl = "";
        private String apiKey = "";
        /** HiAgent's card declares apiKey auth in header "Apikey". */
        private String apiKeyHeader = "Apikey";
        private Map<String, String> extraHeaders = new LinkedHashMap<>();
        /** auto (follow card.capabilities.streaming) | true | false */
        private String streaming = "auto";
        private int connectTimeoutSeconds = 10;
        /** Whole-turn timeout, covers a slow chatflow run plus streaming. */
        private int timeoutSeconds = 120;
        /** client = proxy generates a contextId per user; server = omit on first turn and adopt the server's. */
        private String contextMode = "client";
        /** input_required = resend taskId only while the last task waits for input; never = never resend. */
        private String reuseTask = "input_required";
        /** Metadata key that carries the WeCom userid. */
        private String userIdMetadataKey = "user_id";
        /** Also copy metadata into params.metadata (not only message.metadata). */
        private boolean sendParamsMetadata = true;
        /**
         * Optional HTTP proxy for A2A calls, host:port. Empty (default) = direct connection; the
         * HiAgent A2A endpoint is reached directly on the intranet. Not shared with the WeCom proxy.
         */
        private String httpProxy = "";

        public String getAgentCardUrl() { return agentCardUrl; }
        public void setAgentCardUrl(String v) { this.agentCardUrl = v; }
        public String getRpcUrl() { return rpcUrl; }
        public void setRpcUrl(String v) { this.rpcUrl = v; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String v) { this.apiKey = v; }
        public String getApiKeyHeader() { return apiKeyHeader; }
        public void setApiKeyHeader(String v) { this.apiKeyHeader = v; }
        public Map<String, String> getExtraHeaders() { return extraHeaders; }
        public void setExtraHeaders(Map<String, String> v) { this.extraHeaders = v; }
        public String getStreaming() { return streaming; }
        public void setStreaming(String v) { this.streaming = v; }
        public int getConnectTimeoutSeconds() { return connectTimeoutSeconds; }
        public void setConnectTimeoutSeconds(int v) { this.connectTimeoutSeconds = v; }
        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int v) { this.timeoutSeconds = v; }
        public String getContextMode() { return contextMode; }
        public void setContextMode(String v) { this.contextMode = v; }
        public String getReuseTask() { return reuseTask; }
        public void setReuseTask(String v) { this.reuseTask = v; }
        public String getUserIdMetadataKey() { return userIdMetadataKey; }
        public void setUserIdMetadataKey(String v) { this.userIdMetadataKey = v; }
        public boolean isSendParamsMetadata() { return sendParamsMetadata; }
        public void setSendParamsMetadata(boolean v) { this.sendParamsMetadata = v; }
        public String getHttpProxy() { return httpProxy; }
        public void setHttpProxy(String v) { this.httpProxy = v; }
    }

    public static class SessionProps {
        /** jdbc (default, H2 file DB unless spring.datasource.url is changed) | memory */
        private String store = "jdbc";
        /** Hours of inactivity after which a user starts fresh. 0 = never. */
        private double ttlHours = 24;
        /** user = one session per WeCom user; user_in_chat = separate session per (group chat, user). */
        private String scope = "user";
        private List<String> resetCommands = new ArrayList<>(List.of("重新開始", "重新开始", "/reset", "reset"));
        private String resetReply = "已清除對話，可以重新開始。";

        public String getStore() { return store; }
        public void setStore(String v) { this.store = v; }
        public double getTtlHours() { return ttlHours; }
        public void setTtlHours(double v) { this.ttlHours = v; }
        public String getScope() { return scope; }
        public void setScope(String v) { this.scope = v; }
        public List<String> getResetCommands() { return resetCommands; }
        public void setResetCommands(List<String> v) { this.resetCommands = v; }
        public String getResetReply() { return resetReply; }
        public void setResetReply(String v) { this.resetReply = v; }
    }

    public static class Wecom {
        private boolean enabled = false;
        private String botId = "";
        private String botSecret = "";
        /** Public WeCom: wss://openws.work.weixin.qq.com. A privately deployed WeCom has its own address. */
        private String wsUrl = "wss://openws.work.weixin.qq.com";
        /**
         * Outbound HTTP proxy for the WeCom WebSocket (CONNECT tunnel). Empty = direct. The WeCom
         * host name is sent to the proxy unresolved, so the proxy does the DNS lookup.
         */
        private String proxyHost = "";
        private int proxyPort = 8080;
        /** Only if the proxy asks for Basic auth. */
        private String proxyUser = "";
        private String proxyPassword = "";
        private int heartbeatSeconds = 30;
        private int replyAckTimeoutSeconds = 5;
        /** -1 = retry forever */
        private int maxReconnectAttempts = -1;
        private int workerThreads = 16;
        private String thinkingText = "收到，處理中…";
        /** Minimum seconds between two stream refreshes sent to WeCom. */
        private double streamUpdateIntervalSeconds = 1.0;
        /** Empty = no welcome message on enter_chat. */
        private String welcomeText = "";
        private String unsupportedText = "暫時只支援文字訊息。";
        private String errorText = "後端暫時出錯，請稍後再試。";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean v) { this.enabled = v; }
        public String getBotId() { return botId; }
        public void setBotId(String v) { this.botId = v; }
        public String getBotSecret() { return botSecret; }
        public void setBotSecret(String v) { this.botSecret = v; }
        public String getWsUrl() { return wsUrl; }
        public void setWsUrl(String v) { this.wsUrl = v; }
        public String getProxyHost() { return proxyHost; }
        public void setProxyHost(String v) { this.proxyHost = v; }
        public int getProxyPort() { return proxyPort; }
        public void setProxyPort(int v) { this.proxyPort = v; }
        public String getProxyUser() { return proxyUser; }
        public void setProxyUser(String v) { this.proxyUser = v; }
        public String getProxyPassword() { return proxyPassword; }
        public void setProxyPassword(String v) { this.proxyPassword = v; }
        public int getHeartbeatSeconds() { return heartbeatSeconds; }
        public void setHeartbeatSeconds(int v) { this.heartbeatSeconds = v; }
        public int getReplyAckTimeoutSeconds() { return replyAckTimeoutSeconds; }
        public void setReplyAckTimeoutSeconds(int v) { this.replyAckTimeoutSeconds = v; }
        public int getMaxReconnectAttempts() { return maxReconnectAttempts; }
        public void setMaxReconnectAttempts(int v) { this.maxReconnectAttempts = v; }
        public int getWorkerThreads() { return workerThreads; }
        public void setWorkerThreads(int v) { this.workerThreads = v; }
        public String getThinkingText() { return thinkingText; }
        public void setThinkingText(String v) { this.thinkingText = v; }
        public double getStreamUpdateIntervalSeconds() { return streamUpdateIntervalSeconds; }
        public void setStreamUpdateIntervalSeconds(double v) { this.streamUpdateIntervalSeconds = v; }
        public String getWelcomeText() { return welcomeText; }
        public void setWelcomeText(String v) { this.welcomeText = v; }
        public String getUnsupportedText() { return unsupportedText; }
        public void setUnsupportedText(String v) { this.unsupportedText = v; }
        public String getErrorText() { return errorText; }
        public void setErrorText(String v) { this.errorText = v; }
    }

    /** Settings for the built-in mock A2A agent (profile mock-agent) and mock WeCom (profile mock-wecom). */
    public static class Mock {
        /** context | metadata | none (none = one shared state, simulates broken isolation) */
        private String identity = "context";
        private String apiKey = "test-key";
        private long chunkDelayMs = 150;
        private String wecomBotId = "mock-bot";
        private String wecomSecret = "mock-secret";

        public String getIdentity() { return identity; }
        public void setIdentity(String v) { this.identity = v; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String v) { this.apiKey = v; }
        public long getChunkDelayMs() { return chunkDelayMs; }
        public void setChunkDelayMs(long v) { this.chunkDelayMs = v; }
        public String getWecomBotId() { return wecomBotId; }
        public void setWecomBotId(String v) { this.wecomBotId = v; }
        public String getWecomSecret() { return wecomSecret; }
        public void setWecomSecret(String v) { this.wecomSecret = v; }
    }

    public static class IsolationTest {
        private boolean enabled = false;
        /** JSON script path; empty = built-in name-memory script. */
        private String script = "";
        private boolean parallel = false;
        private boolean exitWhenDone = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean v) { this.enabled = v; }
        public String getScript() { return script; }
        public void setScript(String v) { this.script = v; }
        public boolean isParallel() { return parallel; }
        public void setParallel(boolean v) { this.parallel = v; }
        public boolean isExitWhenDone() { return exitWhenDone; }
        public void setExitWhenDone(boolean v) { this.exitWhenDone = v; }
    }

    public static class Repl {
        private boolean enabled = false;
        private String user = "alice";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean v) { this.enabled = v; }
        public String getUser() { return user; }
        public void setUser(String v) { this.user = v; }
    }
}
