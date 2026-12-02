# Multi-turn conversation

Keep one interactive session open, observe turn completion, interrupt generation,
then close and resume the persisted conversation.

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
mvn compile exec:java -Dexec.args='"/path/to/repository"'
```

The workspace defaults to the current directory. Type a prompt, then use these
application commands:

| Command | Behavior |
| --- | --- |
| `/status` | Show whether the session is idle, generating, or closed |
| `/wait` | Wait for the current turn's result and report its outcome |
| `/interrupt` | Request interruption while generation is active |
| `/close` | Close the runtime session while retaining its ID; do nothing if already closed |
| `/resume` | Reopen from CLI-local history; if already open or no ID is available, show a hint and keep accepting commands |
| `/exit` | Close resources and exit, including during generation |

Try: ask it to remember an invented word, enter `/wait`, `/close`, `/resume`,
then ask for that word and enter `/wait` again. Resume requires the same workspace
and access to the persisted CLI history. The sample explicitly sets
`persistSession(true)` with CLI-local storage; turning persistence off would
make fresh conversations unavailable to `/resume`. The resume ID is kept only
for this application run.

The SDK does not pass the full parent environment to the CLI. The sample passes
`HOME` for the default history location and forwards `QODER_CONFIG_DIR` if set
and nonempty, so a custom history directory is used for both open and resume.

### Differences from TypeScript and Python

The [TypeScript](../../typescript/multi-turn-conversation) and
[Python](../../python/multi-turn-conversation) terminals wait for each turn before
prompting again and use Ctrl+C during generation. This Java sample keeps reading
commands during a turn: use `/interrupt` to request a stop and `/wait` to see its
result. It prints assistant-message text rather than text deltas; see
[Streaming chat](../streaming-chat) for the Java delta example.

## Lifecycle

The terminal thread controls the session, and one worker consumes its cursor.
`send()` completion means input was accepted; a `ResultMessage` marks turn
completion. A result does not close the cursor. A new prompt during generation
is rejected by the sample rather than queued with the SDK's `NEXT` default.
After `/interrupt`, use `/wait` before sending another prompt. An acknowledged
interruption may produce an error result, which is reported as such. On this
path the application closes and automatically resumes from CLI-local history
before accepting the next prompt. Direct continuation after an interrupted error
stalled during verification with SDK 0.2.3 / CLI 1.1.80, so the sample uses this
recovery path.
If recovery fails, the application exits nonzero. Unknown outcomes still fail.
An acknowledgement confirms the control request, not that all generation
stopped: an interrupt can race with turn startup or completion, and a successful
result can still follow. The printed result is the outcome to inspect.

`/interrupt` is a portable terminal command, not a Ctrl+C signal handler.
`/wait` blocks terminal input until the turn finishes. End-of-input waits for
the accepted turn; `/exit` closes immediately. Closing the session also closes
the cursor; closing the application stops its worker and client.

Only `Read`, `Glob`, and `Grep` are visible and preapproved;
`strictMcpConfig(true)` excludes MCP servers from local CLI configuration.
The model is `auto`, with a maximum of eight model turns per request.

## Verify

```bash
mvn -B -ntp clean verify
```

Tests use JUnit 4 and the published SDK's public API. They require no token or
CLI. This directory builds independently when copied out of the repository.

Tests cover result boundaries across two turns, missing/error/unknown results,
interruption outcome handling, suppression of textless output, and persistent
resume configuration. They also check that `/resume` without an ID and repeat
closes leave the application running.
