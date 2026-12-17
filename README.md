# a2a-wecom-proxy

A small Spring Boot middleware that connects a **WeCom (企業微信) smart bot** to an agent that is
published over **A2A** (Agent2Agent protocol v0.3.0, JSON-RPC), for example a HiAgent agent
published "as A2A".

```
WeCom user ──> WeCom smart bot ══(long connection, WSS)══> a2a-wecom-proxy ──(A2A JSON-RPC + SSE)──> A2A agent
                                                        └─ local test mode (HTTP / web page / REPL), no WeCom needed
```

- **Outbound only.** The proxy opens the WebSocket to WeCom itself (smart bot "long connection"
  mode), so it needs no public URL, inbound port or callback domain.
- **One conversation per WeCom user.** Each WeCom `userid` gets its own A2A `contextId`, and the
  `userid` is also sent in the message metadata, so two people talking to the bot never share
  form state.
- **Local test mode.** You can test the A2A side (and the isolation between users) without WeCom,
  from a web page, an HTTP endpoint, a terminal REPL or an automatic two-user check.
- **Architecture ready for HA, without Redis today.** Leader election and message de-duplication
  are interfaces with in-memory defaults; Redis versions are switched on by config.
- **Response permission guard.** Replies that look sensitive are held back until the end of the
  stream and checked against an external permission service (contract drafted, endpoint TBD).

> Status: **draft**. Everything is tested against bundled mocks only (mock A2A agent, mock WeCom
> server, mock permission service). It has not yet been run against a real HiAgent agent or a
> real WeCom bot. See [AGENTS.md](AGENTS.md) for the open questions.

## Requirements

- JDK 17+ (tested with JDK 21)
- Maven 3.9+
- Optional: Redis (only for multi-instance HA), MySQL/PostgreSQL (instead of the default H2 file)

## Quick start (no WeCom, no real agent)

```bash
mvn -B test                     # 22 tests: unit, local mode, WeCom end-to-end, all against mocks
mvn -B -DskipTests package

# 1) Two-user isolation check against the built-in mock agent; exits 0 on PASS
java -jar target/a2a-wecom-proxy-0.1.0-SNAPSHOT.jar \
  --spring.profiles.active=mock-agent --proxy.isolation-test.enabled=true

# 2) Web test page with two users side by side: open http://localhost:8080/
java -jar target/a2a-wecom-proxy-0.1.0-SNAPSHOT.jar --spring.profiles.active=mock-agent
```

Things to try on the test page (mock agent):

| Type | What the mock does |
|---|---|
| `我叫 Alice` then `我叫咩名？` | remembers the name per user (tests isolation) |
| `申請 SYS-A 只讀` then `確認` | multi-turn task: `input-required`, then `completed` on the same taskId |
| `重新開始` | proxy clears this user's mapping; the next message gets a new contextId |
| anything else | echo |

## Test against your real A2A agent (still no WeCom)

```bash
cp .env.example .env    # then fill in A2A_AGENT_CARD_URL and A2A_API_KEY
java -jar target/a2a-wecom-proxy-0.1.0-SNAPSHOT.jar --proxy.isolation-test.enabled=true
```

The isolation check runs the script in `examples/isolation-script.json` (or the same default
script built in). **Change the script to match what your agent can actually answer**: the default
assumes the agent can repeat back a name the user gave earlier in the conversation. If your
agent is a form-filling chatflow, write steps that put different values into the form for two
users and check that neither sees the other's values.

Other ways in:

```bash
# Web page with two users
java -jar target/a2a-wecom-proxy-0.1.0-SNAPSHOT.jar           # http://localhost:8080/

# HTTP
curl -s localhost:8080/local/chat -H 'Content-Type: application/json' \
  -d '{"user_id":"alice","text":"你好"}'
curl -s localhost:8080/local/sessions            # user -> contextId / taskId mapping
curl -s localhost:8080/local/card                # the agent card as the proxy sees it
curl -s -X DELETE localhost:8080/local/sessions/local:alice

# Terminal (switch user with "/user bob")
java -Dstdout.encoding=UTF-8 -jar target/a2a-wecom-proxy-0.1.0-SNAPSHOT.jar --proxy.repl.enabled=true
```

`POST /local/chat` returns the reply shown to the user plus `context_id`, `task_id`, `state`,
`guard` (permission decision), `trace_id` and `error`.

## Connect WeCom

1. In the WeCom admin console create a **smart bot (智能機器人)** and choose the **long connection
   (長連接)** API mode. Note the Bot ID and Secret.
2. Set in `.env` (or the environment):
   ```
   WECOM_ENABLED=true
   WECOM_BOT_ID=...
   WECOM_BOT_SECRET=...
   # only for a privately deployed WeCom:
   # WECOM_WS_URL=wss://your-wecom-host/...
   ```
3. Start the jar. The log shows `WeCom authenticated` once the subscription is accepted.
4. Message the bot. The user first sees the "thinking" text, then the streamed reply.

The server running the proxy must be able to open an outbound WSS connection to the WeCom
address. On an intranet this usually means the corporate HTTP proxy, see
[Network setup](#network-setup).

Turn the local API off in any environment other people can reach: `LOCAL_API_ENABLED=false`
(it has no authentication).

## Network setup

Two outbound connections, each with its own route. Nothing is shared between them.

| Connection | Default | Setting |
|---|---|---|
| WeCom long connection (WSS) | direct | `WECOM_PROXY_HOST` / `WECOM_PROXY_PORT` (+ optional `WECOM_PROXY_USER` / `WECOM_PROXY_PASSWORD`) |
| A2A agent (HTTP/SSE) | **direct** | `A2A_HTTP_PROXY=host:port` only if the agent cannot be reached directly |
| Permission service (HTTP) | direct | `GUARD_HTTP_PROXY=host:port` likewise |

Typical intranet setup: the internal DNS cannot resolve `openws.work.weixin.qq.com` and there
is no direct route out, but the corporate HTTP proxy can reach it. The A2A agent is internal and
is reached directly. So only the WeCom side gets a proxy:

```
WECOM_PROXY_HOST=proxy.example.internal   # your corporate proxy (placeholder)
WECOM_PROXY_PORT=8080
# WECOM_PROXY_USER= / WECOM_PROXY_PASSWORD=  only if the proxy asks for Basic auth
# A2A_HTTP_PROXY stays empty: A2A goes direct
```

How it works:

- The WebSocket goes through an **HTTP CONNECT tunnel**: the proxy receives
  `CONNECT openws.work.weixin.qq.com:443`, then TLS and the WebSocket handshake run inside the
  tunnel end to end.
- **DNS is resolved by the proxy.** The proxy address is passed to the JDK unresolved and the
  target host name is sent to the proxy as text; this server never looks up the WeCom host
  locally. The proxy host itself is resolved by the internal DNS when the connection opens.
- Empty `WECOM_PROXY_HOST` means a direct connection. JVM flags such as `-Dhttps.proxyHost` are
  **not** used by any client, so the behaviour does not depend on how Java was started.
- Basic proxy auth: the JDK turns Basic off for CONNECT tunnels by default. When
  `WECOM_PROXY_USER` is set the proxy switches it back on at startup (system properties
  `jdk.http.auth.tunneling.disabledSchemes` and `jdk.http.auth.proxying.disabledSchemes`), unless
  you already set them with `-D`. NTLM/Kerberos proxies are not supported by the JDK client.

Checking the route from the server (PowerShell: use `curl.exe`, not `curl`):

```
# 1) tunnel: expect "HTTP/1.1 200" for the CONNECT
curl.exe -v -x http://proxy.example.internal:8080 https://openws.work.weixin.qq.com/
# 2) WebSocket handshake through the tunnel: expect "HTTP/1.1 101 Switching Protocols"
curl.exe -v -x http://proxy.example.internal:8080 --http1.1 -H "Connection: Upgrade" -H "Upgrade: websocket" -H "Sec-WebSocket-Version: 13" -H "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==" https://openws.work.weixin.qq.com/
```

A `404` from a plain GET in step 1 only shows that the tunnel and TLS work; it is not a
WebSocket handshake. The final check is to start the jar with `WECOM_ENABLED=true` and real bot
credentials: the log shows `WeCom connecting to ... via HTTP proxy ...` and then
`WeCom authenticated`.

## Configuration

All settings are environment variables (or `.env` lines, or YAML in
`config/application-local.yml`). `.env` is read as a `.properties` file (ISO-8859-1), so put
Chinese texts in environment variables or in `config/application-local.yml` (UTF-8, see
`examples/application-local.example.yml`).

| Variable | Default | Meaning |
|---|---|---|
| `A2A_AGENT_CARD_URL` | | Agent Card URL (`.../.well-known/agent-card.json`) |
| `A2A_RPC_URL` | from `card.url` | JSON-RPC endpoint, if the card's `url` is missing or wrong |
| `A2A_API_KEY` / `A2A_API_KEY_HEADER` | / `Apikey` | API key and the header it goes in |
| `A2A_STREAMING` | `auto` | `auto` (card's `capabilities.streaming`), `true` (`message/stream`), `false` (`message/send`) |
| `A2A_TIMEOUT_SECONDS` | `120` | whole-turn timeout |
| `A2A_CONTEXT_MODE` | `client` | `client`: proxy creates a contextId per user; `server`: agent assigns it |
| `A2A_REUSE_TASK` | `input_required` | resend taskId only while the last task waits for input; `never` to disable |
| `A2A_USER_ID_METADATA_KEY` | `user_id` | metadata key carrying the WeCom userid |
| `A2A_HTTP_PROXY` | empty (direct) | `host:port`, only if the A2A agent is not reachable directly |
| `SESSION_STORE` | `jdbc` | `jdbc` (H2 file `./data/sessions` by default) or `memory` |
| `SESSION_DB_URL` / `_USER` / `_PASSWORD` | H2 file | any JDBC URL (MySQL, PostgreSQL ...) |
| `SESSION_TTL_HOURS` | `24` | idle mapping expires, next message starts a new context |
| `SESSION_SCOPE` | `user` | `user_in_chat`: separate context per user per group chat |
| `WECOM_ENABLED` | `false` | connect to WeCom |
| `WECOM_BOT_ID` / `WECOM_BOT_SECRET` | | smart bot credentials |
| `WECOM_WS_URL` | `wss://openws.work.weixin.qq.com` | long-connection address |
| `WECOM_PROXY_HOST` / `WECOM_PROXY_PORT` | empty / `8080` | HTTP proxy for the WeCom WebSocket only (CONNECT, proxy resolves DNS) |
| `WECOM_PROXY_USER` / `WECOM_PROXY_PASSWORD` | empty | Basic auth for that proxy, if it asks |
| `WECOM_HEARTBEAT_SECONDS` | `30` | ping interval (2 missed = reconnect) |
| `WECOM_THINKING_TEXT` | `收到，處理中…` | first stream frame |
| `WECOM_STREAM_INTERVAL_SECONDS` | `1.0` | minimum gap between stream updates |
| `WECOM_WELCOME_TEXT` | empty | reply when a user opens the chat (`enter_chat`) |
| `HA_MODE` | `memory` | `redis`: leader lock + shared dedup (use profile `redis`) |
| `HA_LEADER_KEY` / `HA_LEADER_TTL_SECONDS` | `agent:wecom:leader` / `30` | Redis lock |
| `GUARD_ENABLED` | `true` | response permission guard on/off |
| `GUARD_SENSITIVE_KEYWORDS` / `_PATTERNS` | empty | comma lists; empty means nothing is sensitive |
| `GUARD_PROVIDER` | `allow_all` | `http` to call the permission service |
| `GUARD_HTTP_URL` / `_API_KEY` / `_API_KEY_HEADER` | / / `Authorization` | permission service |
| `GUARD_HTTP_PROXY` | empty (direct) | `host:port` for the permission service, if needed |
| `GUARD_FAIL_OPEN` | `false` | show the reply if the permission service is down |
| `LOCAL_API_ENABLED` | `true` | `/local/*` and the test page |
| `AUDIT_CONTENT` | `false` | include message text in audit lines |
| `PORT` | `8080` | HTTP port |

Reset commands default to `重新開始`, `重新开始`, `/reset`, `reset`
(`proxy.session.reset-commands`).

## Multi-instance (optional)

Only one instance may hold the WeCom connection for a bot. With Redis:

```bash
SPRING_PROFILES_ACTIVE=redis REDIS_HOST=... java -jar target/a2a-wecom-proxy-0.1.0-SNAPSHOT.jar
```

The instance that gets the lock `agent:wecom:leader` (30 s lease, renewed every 10 s) connects;
the others wait on standby and take over when the lease expires. Message de-duplication moves to
Redis too. The Redis code is written but **not tested against a real Redis yet**.

## Observability

- Every turn gets a `traceId`, printed in each log line as `[traceId]`.
- One JSON audit line per turn on the logger `audit` (no message text unless `AUDIT_CONTENT=true`).
- Micrometer metrics at `/actuator/metrics`: `proxy.turns`, `proxy.turn.duration`,
  `proxy.guard.decisions`, `proxy.wecom.duplicates`, `proxy.wecom.rejected`.
- `/actuator/health`.

## Project layout

See [AGENTS.md](AGENTS.md) for the architecture, the mapping from the design diagram to classes,
decisions and open questions.

## Protocol references

- A2A protocol v0.3.0: https://a2a-protocol.org/v0.3.0/specification/
- WeCom smart bot long connection: the frame format was taken from the official SDKs
  `@wecom/aibot-node-sdk` and `wecom-aibot-python-sdk` (MIT) and the WeCom developer docs
  (stream replies: document path 101031).
