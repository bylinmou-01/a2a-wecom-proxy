# AGENTS.md: handover notes for the next agent

Read this first. It should be enough to pick the project up cold. The README covers how to run
it; this file covers why it is built this way and what is still unknown.

## 1. Purpose

A "permission request agent" runs on an internal agent platform (HiAgent) as a chatflow. Users
should reach it from a WeCom smart bot. HiAgent can publish the agent over **A2A v0.3.0
(JSON-RPC, streaming, API key in header `Apikey`)**, but nothing connects WeCom to A2A. This
proxy is that connector:

- holds the WeCom smart bot **long connection** (outbound WSS, no public callback URL);
- turns each WeCom message into an A2A `message/stream` (or `message/send`) call;
- keeps **one A2A conversation (contextId) per WeCom user**, so users never share form state;
- streams the answer back into WeCom;
- holds back sensitive replies until a permission check passes;
- can be tested locally without WeCom.

The proxy makes no LLM calls itself. All "intelligence" stays in the A2A agent.

## 2. Target architecture and how the code maps to it

The design (from the project owner's diagrams) has these components. Names are kept as class or
interface names on purpose: keep them.

```mermaid
flowchart LR
  subgraph WeCom
    U[WeCom user] --> BOT[Smart bot]
  end
  BOT <== WSS long connection ==> WS[WecomWsClient]
  WS --> MD[MessageDispatcher<br/>msgid dedup + req_id binding]
  MD --> RP[ReplyPipeline]
  RP --> AI[AgentInvoker<br/>Passthrough]
  AI --> A2A[A2aAgentClient<br/>Agent Card + message/stream]
  A2A <-- JSON-RPC / SSE --> AG[HiAgent A2A agent]
  AI --> SS[(SessionStore<br/>user -> contextId, taskId)]
  RP --> G[ResponsePermissionGuard]
  G --> PP[PermissionProvider<br/>HttpPermissionProvider]
  PP --> PS[External permission system]
  G --> SRP[StreamReplyPublisher]
  SRP --> WS
  WS -.-> LE[LeaderElector]
  MD -.-> IS[IdempotencyStore]
  LE -.-> R[(Redis, optional)]
  IS -.-> R
  RP -.-> OB[Observability<br/>traceId, metrics, audit]
  LOCAL[Local test mode<br/>/local/chat, web page, REPL, IsolationRunner] --> RP
```

| Diagram component | Code | Notes |
|---|---|---|
| WecomWsClient | `wecom/WecomWsClient` | JDK `java.net.http.WebSocket`. Subscribe, heartbeat, reconnect with backoff, per-req_id serialised replies, leader election hooks. |
| MessageDispatcher | `wecom/MessageDispatcher` | msgid dedup via `IdempotencyStore`, binds callback req_id to a `StreamReplyPublisher`, worker pool. |
| AgentInvoker (Passthrough) | `agent/AgentInvoker`, `agent/PassthroughAgentInvoker` | Only implementation this phase. Owns session mapping, per-user lock, reset, taskId reuse rules. |
| A2aAgentClient | `a2a/A2aAgentClient`, `a2a/JsonRpcA2aAgentClient`, `a2a/AgentCardDiscovery` | Plain JDK `HttpClient`. Card fetched at startup (non-fatal) and cached. |
| ResponsePermissionGuard | `guard/ResponsePermissionGuard`, `guard/SensitiveContentDetector` | Non-sensitive snapshots stream through; once sensitive, buffer until final, then check. |
| HttpPermissionProvider (+ Adapter) | `guard/PermissionProvider`, `guard/HttpPermissionProvider`, `guard/AllowAllPermissionProvider` | REST adapter with a **draft** contract (section 6). gRPC would be another `PermissionProvider`. |
| StreamReplyPublisher | `wecom/StreamReplyPublisher` | Thinking frame, throttled snapshot frames, final `finish=true` frame via `aibot_respond_msg`. |
| Observability | `observability/TraceContext`, `observability/AuditLogger`, Micrometer in `reply/ReplyPipeline` | traceId in MDC, JSON audit line, counters/timers. |
| Redis leader election `agent:wecom:leader` 30 s | `ha/LeaderElector`, `ha/AlwaysLeaderElector` (default), `ha/RedisLeaderElector` | `HA_MODE=redis` / profile `redis`. Redis impl untested. |
| Redis SETNX dedup | `ha/IdempotencyStore`, `ha/InMemoryIdempotencyStore` (default), `ha/RedisIdempotencyStore` | same switch |
| (not in diagram) channel-independent turn | `reply/ReplyPipeline`, `reply/ReplySink` | Lets WeCom and local mode share one path: invoker -> guard -> sink. |
| (not in diagram) local test mode | `local/*` | Bypasses only the WeCom classes. |

### Connection sequence (as implemented)

```mermaid
sequenceDiagram
  participant P as Proxy (WecomWsClient)
  participant L as LeaderElector
  participant W as WeCom
  loop until stopped
    P->>L: tryAcquire()  (standby: retry every 5 s)
    L-->>P: true
    P->>W: WSS connect
    W-->>P: 101 Switching Protocols
    P->>W: {"cmd":"aibot_subscribe","headers":{"req_id"},"body":{"bot_id","secret"}}
    W-->>P: {"headers":{"req_id"},"errcode":0,"errmsg":"ok"}
    par every 30 s
      P->>W: ping
      W-->>P: ack (2 missed = reconnect)
    and every ttl/3
      P->>L: renew() (false = close)
    and messages
      W-->>P: aibot_msg_callback / aibot_event_callback
      P->>W: aibot_respond_msg (same req_id, stream frames)
    end
    Note over P,W: closed / error / kicked
    P->>L: release()
    Note over P: backoff 1s, 2s, 4s ... 30s
  end
```

A wrong bot_id/secret (non-zero errcode on subscribe) stops the loop instead of retrying.

### One message, end to end

1. WeCom sends `aibot_msg_callback` (`body.msgid`, `from.userid`, `chattype`, `chatid`, `text`).
2. `MessageDispatcher` drops it if the msgid was seen in the last 10 min, else queues it.
3. Worker: extract text (text / voice transcript / mixed / quote), strip leading `@mentions` in
   groups, send the thinking frame, call `ReplyPipeline.handle`.
4. `PassthroughAgentInvoker`: session key `wecom:<userid>` (or `wecom:<chatid>:<userid>`),
   per-key lock, reset command check, load or create the session (new UUID contextId),
   send `message/stream` with `contextId`, `taskId` (only if last state was input-required) and
   metadata `{user_id, channel, chat_type, chat_id, wecom_msgid, wecom_aibotid}`.
5. SSE events go through `ReplyAccumulator` (text so far) to the guard, then to
   `StreamReplyPublisher` (full snapshot per frame, because WeCom replaces the displayed text).
6. On the final event: save contextId/taskId/state, guard decides, final frame `finish=true`.
7. Audit line + metrics.

## 3. Module map

```
src/main/java/com/example/a2awecom/
  A2aWecomProxyApplication.java
  config/    ProxyProperties (all settings, prefix "proxy"), ProxyConfig (A2A client + session store beans)
  a2a/       A2aAgentClient, JsonRpcA2aAgentClient, AgentCardDiscovery, OutgoingMessage,
             ReplyAccumulator (A2A results -> text/state), SseReader, A2aException
  agent/     AgentInvoker, PassthroughAgentInvoker, ChatRequest, ChatReply
  session/   Session, SessionStore, JdbcSessionStore (table proxy_session, schema.sql), InMemorySessionStore
  reply/     ReplySink, CollectingReplySink, ReplyPipeline
  guard/     ResponsePermissionGuard, SensitiveContentDetector, PermissionProvider, HttpPermissionProvider,
             AllowAllPermissionProvider, PermissionCheckRequest, PermissionDecision, GuardConfig
  ha/        LeaderElector, AlwaysLeaderElector, RedisLeaderElector, IdempotencyStore,
             InMemoryIdempotencyStore, RedisIdempotencyStore, HaConfig
  wecom/     WecomWsClient, MessageDispatcher, StreamReplyPublisher, WecomProtocol, WecomConfig
  network/   OutboundProxy (per-client HTTP proxy or direct; CONNECT, unresolved names, Basic auth),
             ProxyAuthEnvironmentPostProcessor (early Basic-auth switch, META-INF/spring.factories)
  observability/ TraceContext, AuditLogger
  local/     LocalChatController (/local/*), IsolationCheck, IsolationRunner, ConsoleRepl
  mock/      MockA2aAgentController (profile mock-agent), MockPermissionController (mock-agent),
             MockWecomServer (profile mock-wecom)
src/main/resources/
  application.yml           env var mapping, defaults
  application-mock-agent.yml points the proxy at the built-in mock agent
  application-redis.yml     HA_MODE=redis + Redis health
  schema.sql                proxy_session table (portable SQL)
  static/index.html         two-user local test page
src/test/java/...           unit tests, LocalModeIntegrationTest, WecomEndToEndTest, WecomViaProxyTest,
                            network/TestHttpProxy (tiny CONNECT proxy for tests)
examples/                   isolation-script.json, application-local.example.yml
```

## 4. How to run and test

```bash
mvn -B test                    # must stay green; 28 tests, all against mocks
mvn -B -DskipTests package
java -jar target/a2a-wecom-proxy-0.1.0-SNAPSHOT.jar --spring.profiles.active=mock-agent   # page on :8080
java -jar target/a2a-wecom-proxy-0.1.0-SNAPSHOT.jar --spring.profiles.active=mock-agent --proxy.isolation-test.enabled=true
```

Profiles:

- `mock-agent`: serves a mock A2A agent at `/mock-a2a/*` and a mock permission service at
  `/mock-permission/check`, and points the proxy at them. Needs a fixed `server.port`.
- `mock-wecom`: serves a mock WeCom long-connection server at `ws://localhost:<port>/mock-wecom`;
  `POST /mock-wecom/push` injects a user message and returns all stream frames. Combine with
  `WECOM_ENABLED=true WECOM_WS_URL=ws://localhost:8080/mock-wecom WECOM_BOT_ID=mock-bot WECOM_BOT_SECRET=mock-secret`.
- `redis`: Redis HA.

What the tests cover (all **mock only**):

| Test | Checks |
|---|---|
| `LocalModeIntegrationTest` | two-user isolation (sequential and parallel), a leak is detected when the agent ignores identity, reset gives a new contextId, multi-turn input-required task keeps its taskId and a finished task is not reused, guard allow/deny/redact and buffering, permission service down fails closed, wrong API key surfaces as an error, `message/send` fallback, HTTP endpoints |
| `WecomEndToEndTest` | subscribe, thinking frame then stream frames, two WeCom users kept apart, JDBC store, msgid de-dup, group `@mention` stripping, reset over WeCom |
| `WecomViaProxyTest` | WeCom WebSocket through a test HTTP proxy that demands Basic auth: CONNECT carries the unresolvable host name (`*.invalid`), so the target is never resolved locally; A2A calls do not touch the proxy |
| `OutboundProxyTest`, `ProxyAuthEnvironmentPostProcessorTest` | direct when no host, unresolved proxy address, `host:port` parsing, no credentials in logs; Basic-for-CONNECT switch set at startup only when a proxy user is configured |
| unit tests | SSE parsing, A2A result folding, UTF-8 truncation at 20480 bytes, text extraction, in-memory dedup TTL |

Not tested at all: reconnect/backoff and the heartbeat dead-connection path against a misbehaving
server, standby/takeover with two instances, the Redis implementations, the real WeCom server,
the real HiAgent agent, the real permission service.

## 5. Decisions and why

1. **Java 17 + Spring Boot 3.5.** The owner's back-office systems are Java; AI services there use
   Spring Boot with Spring AI or LangChain4j.
2. **No Spring AI / LangChain4j / a2a-java SDK for the A2A call (for now).**
   - The proxy does not call an LLM, so Spring AI / LangChain4j add nothing on the hot path.
   - Spring AI's A2A support is in the experimental `spring-ai-agent` project, and LangChain4j's
     `a2aBuilder` wraps a remote agent as a tool; neither documents control over `contextId`,
     `taskId`, message metadata or a custom `Apikey` header, which are exactly what we need.
   - The official `a2a-java` SDK 0.3.x matches protocol 0.3.0, but 1.x targets spec 1.0 and the
     group id changed. While HiAgent's behaviour is unknown we want to see and log the raw JSON.
   - `A2aAgentClient` is an interface; an SDK-based client can replace `JsonRpcA2aAgentClient`
     later without touching anything else. `AgentInvoker` is the place for Spring AI /
     LangChain4j if routing or pre-processing with an LLM is ever needed.
3. **JDK WebSocket for WeCom.** There is no official Java SDK for the smart bot long connection
   (only community ones). The wire format is small and was copied from the official Node and
   Python SDKs. No extra dependency.
4. **contextId is generated by the proxy (`A2A_CONTEXT_MODE=client`).** A per-user UUID is the
   simplest way to give each WeCom user their own conversation, and it is what A2A clients are
   allowed to do. If the server returns a different contextId the proxy adopts it.
5. **taskId is only resent while the task is `input-required` / `auth-required`.** A2A rejects
   messages to a finished task. If the agent errors on a resent taskId, the proxy retries once
   without it.
6. **Stream frames carry the full text, not deltas.** WeCom replaces the displayed content with
   each frame (WeCom docs, stream reply). Frames are throttled (1 s) and a frame is skipped while
   the previous one awaits its ack; the final frame always goes. Max 20480 UTF-8 bytes, truncated
   on a character boundary.
7. **Guard buffers once sensitive, not from the start.** Matches the design: normal content
   streams, sensitive content waits for the final. Already-sent non-sensitive text is replaced by
   the final frame. Fails closed by default.
8. **In-memory HA by default, Redis behind a flag.** The owner asked for no Redis now but
   compatibility with the HA design. The interfaces and lock key/TTL follow the diagram.
9. **Sessions in JDBC (H2 file by default).** Survives restarts with no extra server; point it
   at MySQL/PostgreSQL by URL. Memory store for tests.
10. **Proxy only for WeCom, A2A direct.** The owner tested from the intranet: the internal DNS
    cannot resolve the WeCom host, while a CONNECT through the corporate HTTP proxy reaches it
    (no proxy auth). The A2A agent works directly. So each client has its own route
    (`WECOM_PROXY_*`, `A2A_HTTP_PROXY`, `GUARD_HTTP_PROXY`), all direct by default, and nothing is
    shared. The proxy address is passed unresolved so the proxy does DNS. Every client sets an
    explicit selector, so JVM `-Dhttps.proxyHost` never changes the route by accident. The real
    proxy host is deployment config: never put it in the repo.

## 6. Permission API contract (draft)

`HttpPermissionProvider` sends, for each reply the detector marks sensitive:

```http
POST {GUARD_HTTP_URL}
{GUARD_HTTP_API_KEY_HEADER}: {GUARD_HTTP_API_KEY}
Content-Type: application/json

{"trace_id":"...","channel":"wecom","user_id":"<wecom userid>","session_key":"wecom:<userid>",
 "chat_type":"single","chat_id":"","content":"<full reply>","sensitive_tags":["keyword:..."]}
```

and expects `200 {"allowed": true|false, "redacted_content": "..."|null, "reason": "..."}`.
Anything else (non-2xx, timeout, missing `allowed`) counts as unavailable. This is our proposal;
replace it when the real endpoint is defined. What counts as sensitive is today just keywords /
regexes (`SensitiveContentDetector`); the real rule may come from the agent (e.g. a flag in A2A
metadata) or from the permission system.

## 7. Known unknowns (check these against the real systems)

1. **Does HiAgent tie its per-user variables to our contextId or metadata?** The agent's chatflow
   keeps state in user variables (form data, last question, current task). If HiAgent derives
   its user / conversation id from something else (for example a fixed id per API key), all
   WeCom users would share one state. Run the isolation check against the real agent first, with
   a script that fits its form flow. If it leaks, find out which field HiAgent maps to its user
   id and conversation id and set it (metadata key via `A2A_USER_ID_METADATA_KEY`, or a code
   change in `PassthroughAgentInvoker.metadata()` / `OutgoingMessage.toParams()`).
2. **How HiAgent streams text.** Does it send `artifact-update` chunks with `append`, repeated
   cumulative `message`s, or only a final `task`? `ReplyAccumulator` handles all three
   heuristically; check real logs and tighten it.
3. **Does HiAgent return `input-required` between form turns, or `completed` every turn?** If
   always `completed`, taskId is never reused (fine; contextId carries the conversation).
4. **Agent card `url`.** We assume `card.url` is the JSON-RPC endpoint. If it is wrong or
   internal-only, set `A2A_RPC_URL`.
5. **WeCom address for a private deployment.** Default is the public WeCom address; a privately
   deployed WeCom has its own (`WECOM_WS_URL`). Confirm whether the smart bot long connection is
   available there at all.
6. **Network.** Known: WeCom only through the corporate HTTP proxy (CONNECT works, no auth),
   A2A direct (README "Network setup"). Not yet seen: a full WebSocket handshake (101) and
   `WeCom authenticated` through that proxy. The owner's plain GET on `/` through the tunnel
   returned 404, which is expected for a non-WebSocket request but should be confirmed with the
   handshake check in the README. If the proxy closes idle tunnels, the 30 s heartbeat should
   keep it open; watch for regular reconnects in the log.
7. **Heartbeat interval.** The official SDKs use 30 s; the design says 25 to 30 s (unconfirmed).
8. **Timeouts.** WeCom's limit on how long a stream may stay open is not documented in the SDKs;
   the proxy uses a 120 s A2A timeout. Long agent runs may need a "still working" update or a
   proactive `aibot_send_msg` follow-up.
9. **Permission system contract** (section 6) and what "sensitive" means.
10. **Kick/disconnect events.** If WeCom sends a specific event when another connection takes
    over the bot, handle it explicitly in `WecomWsClient.onFrame` (currently only socket close
    is handled).

## 8. Conventions

- Java 17, 4-space indent, no Lombok. Configuration only through `ProxyProperties` (prefix
  `proxy`) and env vars mapped in `application.yml`; add both when adding a setting, plus a line
  in `.env.example` and the README table.
- Keep the diagram's component names. New behaviour goes behind the existing interfaces
  (`AgentInvoker`, `A2aAgentClient`, `PermissionProvider`, `LeaderElector`, `IdempotencyStore`,
  `SessionStore`, `ReplySink`).
- WeCom classes must not leak into `agent/`, `a2a/`, `guard/` or `reply/`; the local mode must
  keep working without WeCom.
- Never commit secrets, real URLs, hostnames, agent ids or internal names. `.env` and
  `config/application-local.yml` are git-ignored; use placeholders in examples.
- Logs: no message text at INFO except in mocks; audit content only with `AUDIT_CONTENT=true`.
- `mvn -B test` must pass before every commit.

## 9. Next steps

1. Run `--proxy.isolation-test.enabled=true` against the real agent with a script that fits the
   form flow; capture raw SSE events (`logging.level.com.example.a2awecom.a2a=DEBUG`) and record
   the findings for unknowns 1 to 3 here.
2. Connect a test WeCom smart bot (long connection) and verify subscribe, streaming display,
   group chats and the 20480-byte limit.
3. Get the permission API contract and replace or adapt `HttpPermissionProvider`; decide the
   real sensitivity rule.
4. Test Redis HA with two instances (takeover time, duplicate callbacks).
5. Add tests for reconnect/backoff and heartbeat loss using `MockWecomServer` (e.g. a flag to
   stop acking pings or to close the socket).
6. Consider replacing `JsonRpcA2aAgentClient` with the a2a-java SDK once behaviour is known.
7. Handle non-text messages (images, files) if the agent should receive them (A2A file parts).
8. Production hardening: disable `/local/*`, authentication for actuator, log shipping for the
   `audit` logger, container image.
