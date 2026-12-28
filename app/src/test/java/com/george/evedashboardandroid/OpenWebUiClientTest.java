package com.george.evedashboardandroid;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Checks that model answers are cleaned up before being read aloud. */
public class OpenWebUiClientTest {

    @Test
    public void dropsThinkingSections() {
        assertEquals("The answer is 4.",
                OpenWebUiClient.forSpeech("<think>2+2, carry...</think>The answer is 4."));
    }

    @Test
    public void stripsMarkdown() {
        assertEquals("Title. It is not hard. Use the list. See the docs.",
                OpenWebUiClient.forSpeech("# Title\nIt is **not** hard.\n- Use the list\n"
                        + "See [the docs](https://example.com)."));
        assertEquals("Run this: then done.",
                OpenWebUiClient.forSpeech("Run this: ```bash\nls -la\n``` then done."));
    }

    @Test
    public void dropsToolCallAndReasoningBlocks() {
        assertEquals("It is 3 PM.",
                OpenWebUiClient.forSpeech("<details type=\"reasoning\" done=\"true\">\n<summary>Thought</summary>\n"
                        + "hmm\n</details>\n<details type=\"tool_calls\">x</details>\nIt is 3 PM."));
    }

    @Test
    public void joinsLinesIntoSentences() {
        assertEquals("First line. Second line.",
                OpenWebUiClient.forSpeech("First line\n\nSecond line."));
    }
}
