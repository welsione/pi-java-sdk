# Changelog

All notable changes to this project will be documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Changed

- Renamed Java package namespace from `dev.pi.*` to `welsione.pi.*`, including resource
  paths, Maven groupId (`welsione.pi`) and automatic module name (`welsione.pi.sdk`).

## [0.1.0] - 2026-12-16

### Added

- Initial Java 17 port of the pi coding-agent SDK (aligned with pi 1.10.0).
- Agent loop with steering/follow-up queues, serial/parallel tools, hooks and lifecycle events.
- Providers for all pi-ai chat APIs: Anthropic, OpenAI Completions/Responses/Azure,
  OpenAI Codex Responses (SSE + WebSocket), Google GenAI/Vertex/Interactions,
  Mistral, pi-messages, and Amazon Bedrock ConverseStream.
- Image generation APIs (pi-image, openrouter-images, openrouter-chat-images) and
  classifier APIs (pi-decision, openai-decisions, typesafe-system-one,
  cloudflare-workers-ai-system-one, llama-cpp-classify).
- Full pi chat model catalog (1693 models), image catalog (88), classifier catalog (104),
  custom `models.json` providers, remote catalog refresh, virtual models, faux provider
  with deferred responses.
- Built-in tools read/write/edit/bash/powershell/grep/find/ls with injectable operations,
  tool options, truncation, diff/patch generation and per-path mutation queues.
- v3 JSONL session manager with tree/branch/fork/labels/compaction/branch summaries and
  interoperability with TypeScript pi session files.
- Extension runtime: Java ExtensionAPI, event hooks/results, command context, extension UI
  event broker, MCP/tool-search/codemode built-ins, Node bridge for JS/TS extensions.
- Settings manager, resource loader, skills, prompt templates, context files, project trust,
  package manager, image processing, OAuth login/refresh, cache warmer, auto-retry, RPC/print
  modes, CLI argument parser, model resolver, native/custom providers.
- 193 unit/integration tests and open-source project documentation/CI.

[0.1.0]: https://github.com/welsione/pi-java-sdk/releases/tag/v0.1.0
