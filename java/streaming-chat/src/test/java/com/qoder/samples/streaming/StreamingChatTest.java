package com.qoder.samples.streaming;

import com.qoder.sdk.MessageCursor;
import com.qoder.sdk.json.JsonValue;
import com.qoder.sdk.message.AssistantMessage;
import com.qoder.sdk.message.PartialMessage;
import com.qoder.sdk.message.ResultMessage;
import com.qoder.sdk.message.SdkMessage;
import com.qoder.sdk.message.TextBlock;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

public class StreamingChatTest {
    @Test
    public void rejectsUnknownOptionsAndMissingOrBlankWorkspace() {
        for (String[] args : new String[][]{{"--workpace", "."}, {"--workspace"},
                {"--workspace", " "}, {"--workspace", "--typo"}}) {
            assertThrows(IllegalArgumentException.class, () -> StreamingChat.parseArguments(args, new ArrayList<String>()));
        }
    }

    @Test
    public void preservesPromptsAfterEndOfOptions() {
        List<String> prompts = new ArrayList<String>();
        assertEquals(Paths.get("repo").toAbsolutePath().normalize(), StreamingChat.parseArguments(
                new String[]{"--workspace", "repo", "--", "--workspace", "--example"}, prompts));
        assertEquals(Arrays.asList("--workspace", "--example"), prompts);
    }

    @Test
    public void rejectsAllScriptedPromptsBeforeStartingTheSessionIfOneIsBlank() {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> StreamingChat.run(Paths.get("."), Arrays.asList("first", "  ")));
        assertEquals("Empty prompt.", failure.getMessage());
    }

    @Test
    public void deltasReplaceFullMessageButNotLaterFullOnlyMessages() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Cursor cursor = new Cursor(delta("Hello"), delta(" "), delta("world"), assistant("Hello world"),
                assistant("!"), success());
        assertEquals(3, StreamingChat.readTurn(cursor, new PrintStream(bytes, true, "UTF-8")));
        assertEquals("Hello world!" + System.lineSeparator(), bytes.toString("UTF-8"));
        assertFalse(cursor.closed);
    }

    @Test
    public void ignoresNonTextDeltasAndSupportsFullMessageFallback() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Cursor cursor = new Cursor(partial(
                "{\"delta\":{\"type\":\"thinking_delta\",\"text\":\"private reasoning\"}}", null),
                new PartialMessage(null, null, null), assistant("answer"), success());
        assertEquals(0, StreamingChat.readTurn(cursor, new PrintStream(bytes, true, "UTF-8")));
        assertEquals("answer" + System.lineSeparator(), bytes.toString("UTF-8"));
    }

    @Test
    public void newMessageAndNewTurnResetFallbackState() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Cursor cursor = new Cursor(delta("one"), partial("{\"type\":\"message_start\"}", null),
                assistant("two"), success(), assistant("three"), success());
        PrintStream out = new PrintStream(bytes, true, "UTF-8");
        assertEquals(1, StreamingChat.readTurn(cursor, out));
        assertEquals(0, StreamingChat.readTurn(cursor, out));
        assertEquals("onetwo" + System.lineSeparator() + "three" + System.lineSeparator(), bytes.toString("UTF-8"));
        assertFalse(cursor.closed);
    }

    @Test
    public void interleavedSubagentMessagesDoNotPrintOrResetMainStream() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Cursor cursor = new Cursor(delta("main"), partial("{\"type\":\"message_start\"}", "agent-call"),
                partial("{\"delta\":{\"type\":\"text_delta\",\"text\":\"subagent\"}}", "agent-call"),
                AssistantMessage.builder().parentToolUseId("agent-call")
                        .content(Arrays.asList(new TextBlock("subagent"))).build(),
                AssistantMessage.builder().build(), assistant("main"), success());
        assertEquals(1, StreamingChat.readTurn(cursor, new PrintStream(bytes, true, "UTF-8")));
        assertEquals("main" + System.lineSeparator(), bytes.toString("UTF-8"));
    }

    @Test
    public void rejectsErrorUnknownAndMissingResult() {
        assertThrows(IllegalStateException.class, () -> StreamingChat.readTurn(new Cursor(), sink()));
        assertThrows(IllegalStateException.class, () -> StreamingChat.readTurn(new Cursor(
                ResultMessage.builder().wireSubtype("success").wireIsError(true).build()), sink()));
        assertThrows(IllegalStateException.class, () -> StreamingChat.readTurn(new Cursor(
                ResultMessage.builder().wireSubtype("future").build()), sink()));
    }

    private static PartialMessage delta(String text) {
        return partial("{\"type\":\"content_block_delta\",\"delta\":"
                + "{\"type\":\"text_delta\",\"text\":\"" + text + "\"}}", null);
    }

    private static PartialMessage partial(String event, String parentToolUseId) {
        return new PartialMessage(null, null, null, JsonValue.parse(event).asObject(), parentToolUseId);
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
