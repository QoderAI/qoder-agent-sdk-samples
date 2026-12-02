package com.qoder.samples.conversation;

import com.qoder.sdk.MessageCursor;
import com.qoder.sdk.SessionOptions;
import com.qoder.sdk.SessionStorage;
import com.qoder.sdk.message.AssistantMessage;
import com.qoder.sdk.message.ResultMessage;
import com.qoder.sdk.message.SdkMessage;
import com.qoder.sdk.message.TextBlock;
import com.qoder.sdk.message.ThinkingBlock;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Iterator;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class MultiTurnConversationTest {
    @Test
    public void readsExactlyOneResultAndReusesCursorForNextTurn() throws Exception {
        ResultMessage first = success(), second = success();
        Cursor cursor = new Cursor(assistant("one"), first, assistant("two"), second);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, "UTF-8");
        assertSame(first, MultiTurnConversation.readTurn(cursor, out));
        assertTrue(cursor.hasNext());
        assertSame(second, MultiTurnConversation.readTurn(cursor, out));
        assertEquals("one" + System.lineSeparator() + "two" + System.lineSeparator(), bytes.toString("UTF-8"));
        assertFalse(cursor.closed);
    }

    @Test
    public void skipsAssistantMessagesWithoutVisibleText() throws Exception {
        AssistantMessage thinking = new AssistantMessage(null, null, null,
                Arrays.asList(new ThinkingBlock("not output", null, "{}")));
        ResultMessage result = success();
        Cursor cursor = new Cursor(thinking, assistant(" \n\t"), assistant("  answer"), result);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream out = new PrintStream(bytes, true, "UTF-8")) {
            assertSame(result, MultiTurnConversation.readTurn(cursor, out));
        }
        assertEquals("  answer" + System.lineSeparator(), bytes.toString("UTF-8"));
    }

    @Test
    public void invalidResumeAndRepeatedCloseLeaveApplicationRunning() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try (PrintStream out = new PrintStream(bytes, true, "UTF-8");
             MultiTurnConversation app = new MultiTurnConversation(null, Paths.get("."))) {
            System.setOut(out);
            app.resume(); // No SDK client should be needed when no ID is available.
            app.closeSession();
            app.closeSession();
            app.send("still closed");
        } finally {
            System.setOut(original);
        }
        assertEquals("[state] no previous session to resume" + System.lineSeparator()
                + "[state] closed; use /resume" + System.lineSeparator(), bytes.toString("UTF-8"));
    }

    @Test
    public void eofWithoutResultIsFailure() {
        assertThrows(IllegalStateException.class, () -> MultiTurnConversation.readTurn(new Cursor(), sink()));
    }

    @Test
    public void errorNeedsAcknowledgedInterruptAndUnknownAlwaysFails() {
        ResultMessage error = ResultMessage.builder().wireSubtype("error").wireIsError(true).build();
        assertThrows(IllegalStateException.class, () -> MultiTurnConversation.requireTurn(error, false));
        MultiTurnConversation.requireTurn(error, true);
        MultiTurnConversation.requireTurn(success(), false);
        ResultMessage unknown = ResultMessage.builder().wireSubtype("future").build();
        assertThrows(IllegalStateException.class, () -> MultiTurnConversation.requireTurn(unknown, true));
    }

    @Test
    public void resumeUsesCliLocalStorageAndSameWorkspace() {
        SessionOptions options = MultiTurnConversation.options(Paths.get("."), "previous-session");
        assertEquals("previous-session", options.resumeSessionId().get());
        assertEquals(SessionStorage.cliLocal().mode(), options.sessionStorage().mode());
        assertTrue(options.persistSession());
        assertTrue(options.strictMcpConfig());
        assertEquals(Paths.get("."), options.workingDirectory().get());
        assertFalse(MultiTurnConversation.options(Paths.get("."), null).resumeSessionId().isPresent());
        assertEquals(options.tools(), options.allowedTools());
        assertFalse(options.tools().contains("Bash"));
    }

    @Test
    public void forwardsExplicitConfigDirectoryForNewAndResumedSessions() {
        Path workspace = Paths.get(".");
        String configDir = Paths.get("custom-config").toAbsolutePath().toString();
        assertEquals(configDir, MultiTurnConversation.options(workspace, null, configDir)
                .environment().get("QODER_CONFIG_DIR"));
        assertEquals(configDir, MultiTurnConversation.options(workspace, "previous-session", configDir)
                .environment().get("QODER_CONFIG_DIR"));
        assertFalse(MultiTurnConversation.options(workspace, null, null)
                .environment().containsKey("QODER_CONFIG_DIR"));
        assertFalse(MultiTurnConversation.options(workspace, null, "")
                .environment().containsKey("QODER_CONFIG_DIR"));
    }

    private static final class Cursor implements MessageCursor {
        final Iterator<SdkMessage> messages;
        boolean closed;
        Cursor(SdkMessage... messages) { this.messages = Arrays.asList(messages).iterator(); }
        public boolean hasNext() { return messages.hasNext(); }
        public SdkMessage next() { return messages.next(); }
        public void close() { closed = true; }
    }

    private static PrintStream sink() { return new PrintStream(new ByteArrayOutputStream()); }

    private static AssistantMessage assistant(String text) {
        return new AssistantMessage(null, null, null, Arrays.asList(new TextBlock(text)));
    }

    private static ResultMessage success() { return ResultMessage.builder().wireSubtype("success").build(); }
}
