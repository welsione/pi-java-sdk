# pi-java-sdk

[![CI](https://github.com/welsione/pi-java-sdk/actions/workflows/ci.yml/badge.svg)](https://github.com/welsione/pi-java-sdk/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![Java 17+](https://img.shields.io/badge/Java-17%2B-blue.svg)](https://adoptium.net/)
[![Maven](https://img.shields.io/badge/Maven-3.6%2B-c71a36.svg)](https://maven.apache.org/)

A Java 17 port of the [pi coding-agent SDK](https://github.com/earendil-works/pi)
(`@earendil-works/pi-coding-agent`, aligned with **pi 1.10.0**): agent loop, model provider
adapters, tool execution, extension runtime, OAuth, MCP, RPC and pi's v3 JSONL session format.

The SDK follows pi's architecture layer by layer and keeps pi's wire formats and semantics so
sessions, transcripts and configuration stay interoperable with the TypeScript original. It
uses established JVM libraries instead of reimplementing infrastructure:

- **Jackson** (JSON + YAML)
- **OkHttp + okhttp-sse** (HTTP and server-sent events)
- **java-diff-utils** (diff / unified patches for edit)
- **TwelveMonkeys ImageIO** (WebP support alongside JDK ImageIO)
- **AWS SDK for Java v2** (Bedrock ConverseStream, SigV4, event streams)
- JDK `PathMatcher` globbing and `HttpServer` in tests

## Table of Contents

- [Features](#features)
- [Requirements](#requirements)
- [Installation](#installation)
- [Quick Start](#quick-start)
- [Configuration](#configuration)
- [Model Providers](#model-providers)
- [Architecture](#architecture)
- [Extensions](#extensions)
- [Session Format & Compatibility](#session-format--compatibility)
- [Building & Testing](#building--testing)
- [Scope & Limitations](#scope--limitations)
- [Contributing](#contributing)
- [Security](#security)
- [License](#license)

## Features

- **Agent sessions**: `Pi.createAgentSession()`, `AgentSession`, `AgentSessionRuntime`
  (`newSession` / `switchSession` / `fork` / `importFromJsonl`), steering and follow-up queues,
  auto-compaction, auto-retry, cache warming, bug-report summaries, HTML/JSONL export.
- **Providers**: every pi-ai chat API — Anthropic, OpenAI Completions, OpenAI Responses / Azure,
  OpenAI Codex Responses (WebSocket + SSE fallback), Google GenAI / Vertex / Interactions,
  Mistral, pi-messages and Amazon Bedrock ConverseStream.
- **Model catalog**: full pi chat catalog (1693 models), image catalog (88), classifier catalog
  (104), `models.json` custom providers, remote catalog refresh cache, virtual models, native
  `Provider` and custom `ProviderConfig` registration.
- **Image generation & classifiers**: `pi-image`, `openrouter-images`,
  `openrouter-chat-images`; `pi-decision`, `openai-decisions`, `typesafe-system-one`,
  `cloudflare-workers-ai-system-one`, `llama-cpp-classify`.
- **Tools**: `read`, `write`, `edit`, `bash`, `powershell`, `grep`, `find`, `ls` with injectable
  `*Operations` / `*ToolOptions`, truncation limits, diff/patch generation and per-path mutation
  queues.
- **Extensions**: Java `ExtensionAPI` / `ExtensionContext` / `ExtensionRunner`, event hooks with
  results, slash commands, flags, shortcuts, MCP servers, pending namespaces, virtual models,
  headless event-brokered `ExtensionUIContext`, built-in MCP / tool-search / codemode extensions,
  and Node bridge loading of pi `.ts`/`.js` extensions.
- **Storage & config**: v3 JSONL session tree, `settings.json` (global + project), skills,
  prompt templates, context files (`AGENTS.override.md > AGENTS.md > CLAUDE.md`), project trust,
  package manager (`npm:` / `git:` / local packages), MCP (`mcp.json`).
- **Auth**: environment variables, `auth.json` API keys and OAuth credentials, Anthropic
  copy-code/browser login, Codex device-code/browser login, automatic token refresh and custom
  `ProviderOAuth`.
- **Protocols**: JSONL RPC server/client, print/JSON mode, CLI argument parser, model resolver.
- **Testing**: 193 unit/integration tests including local HTTP SSE providers, WebSocket Codex
  transport, fake AWS client Bedrock adapter, faux provider with deferred responses, MCP
  HTTP/stdio, session round-trips and extension runtime.

## Requirements

- Java 17 or newer (CI tests Java 17 and 21)
- Maven 3.6+

## Installation

Build and install the artifact into your local Maven repository:

```bash
mvn clean install
```

Then depend on it from Maven:

```xml
<dependency>
    <groupId>dev.pi</groupId>
    <artifactId>pi-java-sdk</artifactId>
    <version>0.1.0</version>
</dependency>
```

Or Gradle:

```groovy
implementation("dev.pi:pi-java-sdk:0.1.0")
```

The build also produces `-sources.jar` and `-javadoc.jar` artifacts in `target/`.

## Quick Start

```java
import dev.pi.sdk.ai.ThinkingLevel;
import dev.pi.sdk.core.CreateAgentSessionResult;
import dev.pi.sdk.core.Pi;
import java.util.List;

public class Main {
    public static void main(String[] args) {
        CreateAgentSessionResult result = Pi.createAgentSession(new Pi.Options()
                .model("anthropic/claude-sonnet-4-5")
                .thinkingLevel(ThinkingLevel.HIGH)
                .tools(List.of("read", "grep", "find", "ls"))); // read-only allowlist

        var session = result.session;
        try {
            session.subscribe(event -> {
                // handle streaming updates, tool events, settled markers...
            });
            session.prompt("What does this project do?");
            System.out.println(session.getLastAssistantText());
        } finally {
            session.dispose();
        }
    }
}
```

Ad-hoc providers can be configured with `models.json` or registered programmatically:

```java
Models.ProviderConfig config = new Models.ProviderConfig();
config.api = "openai-completions";
config.baseUrl = "http://localhost:8000/v1";
config.apiKey = "$MY_PROVIDER_API_KEY"; // literal, $ENV, ${ENV}, or !command

Model model = Models.custom("my-provider", "my-model")
        .name("My Model")
        .api("openai-completions")
        .baseUrl("http://localhost:8000/v1")
        .contextWindow(128_000)
        .maxTokens(8_192)
        .build();
Models.registerProvider("my-provider", config, List.of(model));
```

Streaming directly:

```java
ModelRuntime runtime = ModelRuntime.forModel(model);
runtime.setRuntimeApiKey("my-provider", "test-key");
AssistantMessageEventStream stream = runtime.streamSimple(model,
        List.of(new Message.UserMessage(List.of(new Content.TextContent("hi")), System.currentTimeMillis())),
        StreamOptions.builder().reasoning(ThinkingLevel.OFF).build());
Message.AssistantMessage message = stream.awaitResult();
```

### CLI Demo

```bash
mvn package
mvn dependency:build-classpath -Dmdep.outputFile=cp.txt
java -cp "target/pi-java-sdk-0.1.0.jar:$(cat cp.txt)" \
  dev.pi.sdk.cli.PiCli --model anthropic/claude-sonnet-4-5 "list the files in this directory"
java -cp "target/pi-java-sdk-0.1.0.jar:$(cat cp.txt)" dev.pi.sdk.cli.PiCli --repl
```

## Configuration

Existing pi installations work without migration:

- `~/.pi/agent/models.json` — custom providers/models (`apiKey` literals, `$ENV`/`${ENV}`
  templates, or `!command` resolution)
- `~/.pi/agent/auth.json` — stored `api_key` and `oauth` credentials
- `~/.pi/agent/settings.json` — defaults (`defaultProvider`, `defaultModel`,
  `defaultThinkingLevel`, compaction/retry/images/UI settings)
- `<cwd>/.pi/settings.json` — project settings (merged over global)
- `~/.pi/agent/mcp.json` — MCP servers (stdio or Streamable HTTP); opt-in for SDK sessions via
  `Pi.Options.mcpEnabled(true)`
- `~/.pi/agent/extensions` and `<cwd>/.pi/extensions` — JS/TS extensions loaded via Node bridge

`Pi.Options.agentDir(...)` overrides the global config directory.

## Model Providers

| API id | Provider(s) |
|---|---|
| `anthropic-messages` | Anthropic |
| `openai-completions` | OpenAI-compatible endpoints, many providers |
| `openai-responses`, `azure-openai-responses` | OpenAI Responses, Azure |
| `openai-codex-responses` | OpenAI Codex (WebSocket + SSE fallback) |
| `google-generative-ai`, `google-vertex` | Google GenAI / Vertex |
| `google-interactions` | Google Interactions |
| `mistral-conversations` | Mistral |
| `pi-messages` | pi messages protocol |
| `bedrock-converse-stream` | Amazon Bedrock (AWS SDK v2) |
| `pi-image`, `openrouter-images`, `openrouter-chat-images` | Image generation |
| `pi-decision`, `openai-decisions`, `typesafe-system-one`, `cloudflare-workers-ai-system-one`, `llama-cpp-classify` | Classifiers |

Provider hooks (`transformHeaders`, `onPayload`, `onResponse`, `onProviderStreamEvent`) are
wired across the chat adapters and image/classifier options, with extension events
`before_provider_headers`, `before_provider_request`, `after_provider_response` and
`provider_stream_event`.

## Architecture

```
dev.pi.sdk.ai        ← pi-ai: messages/content blocks, model catalogs, credentials, streaming,
                       image + classifier APIs, provider adapters, faux provider, virtual
                       models, model collections (`ModelCollections`), lazy streams
dev.pi.sdk.agent     ← agent loop, steering/follow-up queues, serial/parallel tools, hooks, events
dev.pi.sdk.session   ← v3 JSONL session tree, context building, compaction, branch summaries,
                       forking, listing
dev.pi.sdk.tools     ← read/write/edit/bash/powershell/grep/find/ls + operations/options
dev.pi.sdk.core      ← Pi facade, AgentSession, AgentSessionRuntime, SettingsManager,
                       DefaultResourceLoader, ModelRuntime/ModelResolver, skills, prompts,
                       context files, image resize/convert, trust, packages, cache warmer,
                       auto-retry, extension runtime, print/RPC modes, theme/text helpers
dev.pi.sdk.mcp       ← MCP stdio + Streamable HTTP client, tool adapters (`mcp__server__tool`)
dev.pi.sdk.rpc       ← JSONL RPC server/client
dev.pi.sdk.cli       ← CLI argument parser + demo REPL
dev.pi.sdk.util      ← Json, CancellationToken, Ids
```

## Extensions

- **Java extensions**: implement `ExtensionFactory`, register tools/commands/events/flags/
  shortcuts, hook `input`, `before_agent_start`, `context`, `tool_call`, `tool_result`,
  `before_provider_*`, `after_provider_response`, `provider_stream_event`, `session_*`,
  `resources_discover`, `project_trust`, `user_bash`, etc.
- **JS/TS extensions**: loaded through `JsExtensionHost` using the installed pi package's jiti
  loader when `node` and `@earendil-works/pi-coding-agent` are available (override with
  `PI_NODE_PACKAGE_PATH`).
- **Built-ins**: `Extensions.createMcpExtension()`, `createToolSearchExtension()`,
  `createCodemodeExtension()`, `createLlamaExtension()`.
- `ExtensionUIContext` implements dialogs/status/widgets/themes as a headless event broker
  (`EXTENSION_UI_REQUEST` session events with timeout/abort fallbacks).

## Session Format & Compatibility

- v3 JSONL entry tree (`id`/`parentId`), 8-hex entry ids, `--<mangled-cwd>--` session directory
  layout, compaction markers, context edits, model/thinking-level change entries.
- Wire stop reasons: `pending/stop/length/toolUse/error/aborted/deferred`; failures are encoded
  in the stream rather than thrown.
- System prompt is replayed structured state (`preamble`, `tools`, `rules`, `project_context`,
  `skills`, `model`, `cwd`, ...) with `toolsAdded`/`toolsRemoved` deltas.
- Session files are interoperable with pi 1.10.0 in both directions.

## Building & Testing

```bash
mvn clean test     # 193 tests
mvn clean package  # main jar + sources jar + javadoc jar
mvn clean verify   # full CI build
```

Live smoke checks used during development (not part of CI) covered an OpenAI-compatible
endpoint from `models.json` (`openai-completions` and `openai-responses` text + tool loop),
a live Streamable HTTP MCP server, and bidirectional session-format interop with pi 1.10.0.

## Scope & Limitations

Per the SDK-only scope, the interactive TUI is **not** ported (`InteractiveMode`, terminal
components, live `/llama` TUI rendering). SDK-side equivalents are implemented: headless
`ExtensionUIContext`, `UiTheme`/`UiText`, `/llama` non-interactive subcommands and
`Modes.runPrintMode/runRpcMode`.

Other notes:

- Deferred-response handles are implemented for the faux provider; pi's built-in HTTP
  providers do not emit deferred handles either.
- `highlightCode` is a lightweight ANSI highlighter rather than a full tree-sitter engine.
- A few pi-ai utility modules are exposed as grouped Java classes (e.g. `Thinking`, `Overflow`,
  `Retry`, `CacheWarming`, `ClientIdentity`, `JsonParse`, `StreamingJsonParser`) instead of one
  class per TypeScript function.
- Built-in `llama.cpp` interactive UI flows are replaced by non-interactive `/llama` subcommands
  (`list`, `refresh`, `load`, `unload`, `download`, `props`).

See [CHANGELOG.md](CHANGELOG.md) for release history.

## Contributing

Contributions are welcome! Please read [CONTRIBUTING.md](CONTRIBUTING.md) and our
[Code of Conduct](CODE_OF_CONDUCT.md) before opening an issue or pull request. Use the issue
templates and include minimal reproductions and environment details.

## Security

Please report vulnerabilities privately as described in [SECURITY.md](SECURITY.md) instead of
opening a public issue.

## License

[MIT](LICENSE) © 2026 welsione. This project is a port of the MIT-licensed
[pi coding agent](https://github.com/earendil-works/pi); see [NOTICE](NOTICE) for details.
