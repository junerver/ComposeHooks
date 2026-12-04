# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Changed

- Upgraded the build to AGP 9, Kotlin 2.4 and Gradle 9.9, and aligned `compileSdk` at 37 across all modules.
- Bumped Compose Multiplatform and the core Kotlin/Arrow/serialization dependencies.

### Fixed

- wasmJs timezone data now loads correctly and preserves offset minutes.

## [2.4.0] - Unreleased

### Added

- `wasmJs` (Web/WASM) target for both `hooks2` and `ai`, so Compose Multiplatform apps can use the hooks in the browser.
- Timezone support on wasmJs backed by `@js-joda/timezone`.

### Fixed

- Preserve queued `usePrevious` values and cache nullable recursive results.
- Serialize reducer dispatches so concurrent updates keep their order.
- Preserve persistent state subtypes and recover reads after re-instantiation.
- Pausable effects now cancel their jobs when paused.
- Stabilized table rows, table requests, state machine, sensor, biometric and key-press hooks.
- Retired stale empty `useRequest` plugins and disposed their scopes.
- Allow nullable values in `useUndo` history.

### Testing

- Added multiplatform contract tests for state, toggle, update, tuple and table hooks; line coverage stays around 80%.

## [2.3.0] - 2026-06-17

### Added

- `useAsr` and `useTts` hooks in the `ai` module.
- `useSse` hook for SSE / streaming connections.
- Token usage statistics with a reactive `TokenUsageTracker`.
- Preset model IDs for all supported providers, including DeepSeek v4 and MiMo v2.5 thinking mode.
- Categorized hooks home page and missing hook examples in the sample app.

### Fixed

- Duplicate `Done` event in streaming AI responses.
- XML tool-call parsing for MiMo API responses.
- Tool schema `$ref` compatibility with LLM APIs.
- `derivedStateOf` replacement in the `ai` module.

[Unreleased]: https://github.com/junerver/ComposeHooks/compare/v2.4.0-beta-1...HEAD
[2.4.0]: https://github.com/junerver/ComposeHooks/compare/v2.3.0...HEAD
[2.3.0]: https://github.com/junerver/ComposeHooks/compare/v2.2.2-beta-3...v2.3.0
