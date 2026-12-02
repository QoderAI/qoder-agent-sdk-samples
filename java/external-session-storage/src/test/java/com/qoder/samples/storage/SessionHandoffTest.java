package com.qoder.samples.storage;

import com.qoder.sdk.MessageCursor;
import com.qoder.sdk.QoderClient;
import com.qoder.sdk.SessionOptions;
import com.qoder.sdk.SessionStorage;
import com.qoder.sdk.auth.Auth;
import com.qoder.sdk.message.MirrorErrorMessage;
import com.qoder.sdk.message.ResultMessage;
import com.qoder.sdk.message.SdkMessage;
import com.qoder.sdk.session.InMemorySessionStore;
import com.qoder.sdk.session.LocalSessionHistory;
import com.qoder.sdk.session.SessionKey;
import com.qoder.sdk.session.VersionToken;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SessionHandoffTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void everyLaunchUsesTheExternalStoreWithoutTools() {
        InMemorySessionStore store = new InMemorySessionStore();
        SessionOptions first = SessionHandoff.options(Paths.get("."), store, null, null);
        assertEquals(SessionStorage.external(store).mode(), first.sessionStorage().mode());
        assertSame(store, first.sessionStorage().externalStore().get());
        assertFalse(first.resumeSessionId().isPresent());
        assertEquals(Collections.emptyList(), first.explicitTools().get());
        assertTrue(first.strictMcpConfig());
        assertTrue(first.persistSession());
        assertEquals(Integer.valueOf(1), first.maxTurns().get());
        assertEquals(Paths.get("."), first.workingDirectory().get());

        SessionOptions resumed = SessionHandoff.options(Paths.get("."), store, "previous-session", null);
        assertEquals("previous-session", resumed.resumeSessionId().get());
        assertSame(store, resumed.sessionStorage().externalStore().get());
        assertEquals(Collections.emptyList(), resumed.explicitTools().get());
        assertTrue(resumed.strictMcpConfig());
        assertTrue(resumed.persistSession());
    }

    @Test
    public void forwardsOnlyAnExplicitAbsoluteConfigDirectory() throws Exception {
        Path workspace = temp.newFolder("work").toPath();
        InMemorySessionStore store = new InMemorySessionStore();
        String config = temp.newFolder("config with spaces").getAbsolutePath();
        for (String resume : new String[]{null, "previous-session"}) {
            assertEquals(config, SessionHandoff.options(workspace, store, resume, config)
                    .environment().get("QODER_CONFIG_DIR"));
            for (String absent : new String[]{null, ""}) {
                assertFalse(SessionHandoff.options(workspace, store, resume, absent)
                        .environment().containsKey("QODER_CONFIG_DIR"));
            }
            assertThrows(SessionHandoff.SampleFailure.class,
                    () -> SessionHandoff.options(workspace, store, resume, "relative/path"));
        }
    }

    @Test
    public void removesOnlyTheSampleRootFromCliLocalHistory() throws Exception {
        Path workspace = temp.newFolder("work").toPath().toRealPath();
        Path config = temp.newFolder("config").toPath();
        // Seed CLI-local JSONL files in the disposable config, without launching a CLI.
        Path bucket = Files.createDirectories(config.resolve("projects")
                .resolve(workspace.toString().replaceAll("[^a-zA-Z0-9]", "-")));
        byte[] record = "{\"type\":\"user\",\"uuid\":\"user-1\",\"message\":{\"content\":\"sample\"}}\n"
                .getBytes(StandardCharsets.UTF_8);
        Path root = Files.write(bucket.resolve("sample-session.jsonl"), record);
        Path other = Files.write(bucket.resolve("other-session.jsonl"), record);
        Path sidecar = Files.createFile(Files.createDirectory(bucket.resolve("sample-session")).resolve("sidecar"));
        SessionOptions options = SessionHandoff.options(workspace, new InMemorySessionStore(), null, config.toString());
        try (QoderClient client = QoderClient.builder().auth(Auth.accessTokenEnv()).build()) {
            LocalSessionHistory history = client.localHistory(options);
            assertTrue(history.info("sample-session").isPresent());
            assertTrue(SessionHandoff.deleteLocalTranscript(history, "sample-session"));
            assertFalse(SessionHandoff.deleteLocalTranscript(history, "sample-session"));
        }
        assertFalse(Files.exists(root));
        assertTrue(Files.exists(other));
        assertTrue(Files.exists(sidecar));
    }

    @Test
    public void returnsTheSuccessfulResultAndClosesTheCursor() {
        ResultMessage success = ResultMessage.builder().wireSubtype("success").result("stored").build();
        Cursor cursor = new Cursor(success);
        assertSame(success, SessionHandoff.consume(cursor));
        assertTrue(cursor.closed);
    }

    @Test
    public void aMirrorErrorFailsTheRunEvenAfterASuccessfulResult() {
        Cursor cursor = new Cursor(
                ResultMessage.builder().wireSubtype("success").build(),
                new MirrorErrorMessage(null, null, null, "append timed out"));
        SessionHandoff.SampleFailure failure =
                assertThrows(SessionHandoff.SampleFailure.class, () -> SessionHandoff.consume(cursor));
        assertEquals("SessionStore could not persist the transcript: append timed out", failure.getMessage());
        assertTrue(cursor.closed);
    }

    @Test
    public void aMirrorErrorWithoutDetailsStillFailsTheRun() {
        Cursor cursor = new Cursor(new MirrorErrorMessage(null, null, null));
        SessionHandoff.SampleFailure failure =
                assertThrows(SessionHandoff.SampleFailure.class, () -> SessionHandoff.consume(cursor));
        assertEquals("SessionStore could not persist the transcript: no details", failure.getMessage());
        assertTrue(cursor.closed);
    }

    @Test
    public void externalCleanupDeletesTheReportedSessionOnExit() throws Exception {
        List<String> deleted = new ArrayList<>();
        try (PrintStream out = new PrintStream(new ByteArrayOutputStream());
             AutoCloseable cleanup = SessionHandoff.externalTranscriptCleanup(id -> {
                 deleted.add(id);
                 return CompletableFuture.completedFuture(null);
             }, "host-a-session", out)) {
            assertTrue(deleted.isEmpty());
        }
        assertEquals(Collections.singletonList("host-a-session"), deleted);
    }

    @Test
    public void externalCleanupFailureDoesNotReplaceTheHandoffFailure() {
        SessionHandoff.SampleFailure primary = new SessionHandoff.SampleFailure("handoff failed");
        RuntimeException storeFailure = new RuntimeException("store unavailable");
        CompletableFuture<Void> deletion = new CompletableFuture<>();
        deletion.completeExceptionally(storeFailure);
        for (boolean handoffFailed : new boolean[]{true, false}) {
            Exception failure = assertThrows(Exception.class, () -> {
                try (PrintStream out = new PrintStream(new ByteArrayOutputStream());
                     AutoCloseable cleanup = SessionHandoff.externalTranscriptCleanup(id -> deletion,
                             "host-a-session", out)) {
                    if (handoffFailed) throw primary;
                }
            });
            Throwable cleanupFailure = failure;
            if (handoffFailed) {
                assertSame(primary, failure);
                assertEquals(1, failure.getSuppressed().length);
                cleanupFailure = failure.getSuppressed()[0];
            }
            assertTrue(cleanupFailure instanceof ExecutionException);
            assertSame(storeFailure, cleanupFailure.getCause());
        }
    }

    @Test
    public void failsOnErrorResultsAndMissingResults() {
        Cursor error = new Cursor(ResultMessage.builder().wireSubtype("error").wireIsError(true).build());
        assertThrows(SessionHandoff.SampleFailure.class, () -> SessionHandoff.consume(error));
        assertTrue(error.closed);
        Cursor empty = new Cursor();
        assertThrows(SessionHandoff.SampleFailure.class, () -> SessionHandoff.consume(empty));
        assertTrue(empty.closed);
    }

    @Test
    public void theResumedResponseMustContainTheMarker() {
        SessionHandoff.requireMarker("The marker is session-storage-1.", "session-storage-1");
        assertThrows(SessionHandoff.SampleFailure.class,
                () -> SessionHandoff.requireMarker("I do not know.", "session-storage-1"));
    }

    @Test
    public void redisKeysEncodeEverySegmentAndSeparateChildren() {
        RedisSessionStore store = new RedisSessionStore(null, "app:sessions::");
        SessionKey root = SessionKey.of("/work/repo:1", "session-1");
        SessionKey child = SessionKey.of("/work/repo:1", "session-1", "subagents/agent:1");
        String project = RedisSessionStore.encoded("/work/repo:1");
        String session = RedisSessionStore.encoded("session-1");
        assertEquals("/work/repo:1", RedisSessionStore.decoded(project));
        assertFalse(project.contains(":") || project.contains("/") || project.contains("="));
        assertEquals(session + ":main", RedisSessionStore.member(root));
        assertEquals(session + ":child:" + RedisSessionStore.encoded("subagents/agent:1"),
                RedisSessionStore.member(child));
        assertEquals("app:sessions:entries:" + project + ":" + session + ":main",
                store.transcriptKey("entries", root));
        assertEquals("app:sessions:index:" + project, store.indexKey("/work/repo:1"));
        // The seal of a whole session is a different key from the seal of its root transcript.
        assertEquals("app:sessions:sealed:" + project + ":" + session, store.sessionSealKey("/work/repo:1", "session-1"));
        assertEquals("app:sessions:sealed:" + project + ":" + session + ":main", store.transcriptKey("sealed", root));
        store.close();
    }

    @Test
    public void postgresRejectsUnsafeTablePrefixesAndUrlsWithoutEchoingThem() {
        for (String prefix : new String[]{"", "1table", "name; DROP TABLE x", "has-dash", "has space"}) {
            assertThrows(prefix, IllegalArgumentException.class, () -> new PostgresSessionStore(null, prefix));
        }
        new PostgresSessionStore(null, "tenant_1").close();
        for (String url : new String[]{null, "mysql://user:secret@host/db", "postgresql:secret", "not a url secret",
                "postgresql://user:secret%xx@localhost/db", "postgresql://localhost/too/many?password=secret"}) {
            IllegalArgumentException invalid =
                    assertThrows(IllegalArgumentException.class, () -> PostgresSessionStore.open(url));
            assertEquals("Use postgresql://user:password@host:port/database.", invalid.getMessage());
            assertEquals(null, invalid.getCause());
        }
        assertEquals(VersionToken.initial(), PostgresSessionStore.token(0));
        assertEquals("3", PostgresSessionStore.token(3).value());
    }

    @Test
    public void postgresSplitsRawCredentialsBeforeDecodingUtf8AndKeepsLiteralPlus() throws SQLException {
        Properties properties = postgresProperties(
                "postgresql://u%3A%E7%94%A8+%2B:p%40%E5%AF%86+%2B:%25@[::1]:5433/db+name?sslmode=require");
        assertEquals("u:用++", properties.getProperty("user"));
        assertEquals("p@密++:%", properties.getProperty("password"));
        assertEquals("[::1]", properties.getProperty("PGHOST"));
        assertEquals("5433", properties.getProperty("PGPORT"));
        assertEquals("db+name", properties.getProperty("PGDBNAME"));
        assertEquals("require", properties.getProperty("sslmode"));
    }

    @Test
    public void postgresUsesTheDriverDefaultDatabaseWhenThePathIsEmpty() throws SQLException {
        for (String path : new String[]{"", "/"}) {
            Properties properties = postgresProperties(
                    "postgres://user%3Aname@localhost" + path + "?ApplicationName=sample+name%2Btag");
            assertEquals("user:name", properties.getProperty("user"));
            assertEquals("user:name", properties.getProperty("PGDBNAME"));
            assertEquals("sample name+tag", properties.getProperty("ApplicationName"));
        }
    }

    @Test
    public void postgresConnectionErrorsDoNotExposeTheDriverUrl() {
        SQLException failure = assertThrows(SQLException.class, () -> PostgresSessionStore.open(
                "postgresql://localhost/db?password=secret", new org.postgresql.Driver() {
                    @Override
                    public Connection connect(String jdbc, Properties credentials) throws SQLException {
                        throw new SQLException("Connection failed: " + jdbc, "08001", 42);
                    }
                }));
        assertEquals("Could not open the PostgreSQL connection.", failure.getMessage());
        assertEquals("08001", failure.getSQLState());
        assertEquals(42, failure.getErrorCode());
        assertEquals(null, failure.getCause());
    }

    private static Properties postgresProperties(String url) throws SQLException {
        Properties parsed = new Properties();
        PostgresSessionStore.open(url, new org.postgresql.Driver() {
            @Override
            public Connection connect(String jdbc, Properties credentials) {
                assertFalse(jdbc.contains("@")); // The fixtures have userinfo but no @ in their path or query.
                parsed.putAll(org.postgresql.Driver.parseURL(jdbc, credentials));
                return null;
            }
        });
        return parsed;
    }

    @Test
    public void adapterFailuresCompleteTheStageInsteadOfBeingThrown() throws Exception {
        SessionKey key = SessionKey.of("project", "session");
        // Without a client or connection every command fails; the failure must arrive through the stage.
        RedisSessionStore redis = new RedisSessionStore(null);
        PostgresSessionStore postgres = new PostgresSessionStore(null);
        assertTrue(failure(redis.load(key)) instanceof NullPointerException);
        assertTrue(failure(postgres.load(key)) instanceof NullPointerException);
        redis.close();
        postgres.close();
        assertTrue(failure(redis.load(key)) instanceof RejectedExecutionException);
        assertTrue(failure(postgres.deleteSessionTree("project", "session")) instanceof RejectedExecutionException);
    }

    private static Throwable failure(CompletionStage<?> stage) {
        return assertThrows(ExecutionException.class,
                () -> stage.toCompletableFuture().get(10, TimeUnit.SECONDS)).getCause();
    }

    private static final class Cursor implements MessageCursor {
        final Iterator<SdkMessage> messages;
        boolean closed;

        Cursor(SdkMessage... messages) { this.messages = Arrays.asList(messages).iterator(); }
        public boolean hasNext() { return messages.hasNext(); }
        public SdkMessage next() { return messages.next(); }
        public void close() { closed = true; }
    }
}
