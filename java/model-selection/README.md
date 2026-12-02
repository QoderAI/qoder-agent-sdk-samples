# Model selection

Read the live model catalog, choose a model and advertised context/reasoning
parameters, then apply the choice through a model policy callback.

## Requirements

Use JDK 11 or later (17 recommended), Maven 3.6.3 or later, and
`QODER_PERSONAL_ACCESS_TOKEN` from your environment. The standalone POM resolves
`com.qoder.sdk:qoder-agent-sdk:0.2.5` from Maven Central and compiles for Java 8.
Leave `QODERCLI_PATH` unset to use the SDK's managed CLI 1.1.80.
See [Java runtime notes](../README.md#runtime); CLI 1.1.81+ is incompatible
with this SDK's separate-process mode.

Runtime queries use your account and may consume credits. Choose a workspace
whose contents you may send to Qoder; assistant output can include that content.
Do not put credentials in prompts or command arguments.

## Run

From this directory:

```bash
mvn compile exec:java
```

Choose a displayed number or value; Enter accepts the displayed default.
An optional prompt can follow:

```bash
mvn compile exec:java -Dexec.args='"Explain runtime model discovery in one sentence."'
```

For a noninteractive check using the catalog defaults:

```bash
mvn compile exec:java -Dexec.args='--defaults "Reply with only MODEL_OK."'
```

## Catalog and callback

A discovery session calls `getAvailableModels()` and closes before waiting for
terminal input. Disabled models are excluded. There is no hardcoded list of
account-specific model IDs.

Optional metadata comes from `ModelInfo.raw()`: context windows combine
`availableContextWindows` and `context_config`; reasoning choices combine
`efforts` and `thinking_config.enabled.efforts`. Malformed entries are ignored.
Defaults must be present among advertised choices; otherwise the first valid
choice is used. Absent choices leave that parameter to the model default.

A second query installs `ModelSelection.policy(...)`. When a nonempty catalog
is supplied, the callback validates that the selected model remains enabled and
checks the chosen context window and reasoning effort against that catalog's
entry for the same model ID, not against the metadata captured at selection
time. It then returns the cached `ModelPolicyResult` immediately and never
waits for terminal input. Context and reasoning values are structured
`parameters`, not text appended to the prompt. The callback log confirms actual
invocation.

Both phases pass an explicit empty `tools` list to disable built-in tools;
leaving `tools` unset would keep the CLI defaults. `strictMcpConfig(true)` also
excludes MCP servers from CLI configuration. Neither phase writes a CLI-local
transcript (`persistSession(false)`), and the execution query is limited to one
turn. Empty catalogs, unavailable selections, unsupported SDK/CLI capabilities,
and unsuccessful results fail explicitly. Discovery and query resources close
on success and failure.

## Verify

```bash
mvn -B -ntp clean verify
```

Tests use JUnit 4 and only the published SDK's public API. They require no token
or CLI. This directory builds independently when copied out of the repository.

Tests cover catalog metadata, malformed fields, disabled models, input
selection, stale catalogs, withdrawn parameter choices, structured policy
parameters, and the text-only, non-persistent session options. Real model
choices depend on your account and runtime; they are not stored as fixtures.
