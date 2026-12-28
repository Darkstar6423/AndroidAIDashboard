package com.george.evedashboardandroid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** The question sent to Open WebUI keeps the recognizer's wording, minus the wake word. */
public class WakeWordTest {

    private static final List<String> WAKE = ServerSettings.DEFAULT_WAKE_WORDS;

    @Test
    public void wakePhrasesFromSettingsText() {
        // Trimmed, blank lines and repeats (any case) dropped, commas also separate.
        assertEquals(Arrays.asList("Hey Eve", "Computer", "OK Jarvis"),
                ServerSettings.parseWakeWords(" Hey Eve \n\nComputer\ncomputer, OK   Jarvis,hey eve"));
    }

    @Test
    public void customWakePhrase() {
        assertEquals("Lights on", VoiceCommandService.questionAfterWakeWord(
                "Okay computer, lights on", Arrays.asList("okay computer")));
    }

    @Test
    public void keepsCapitalsAndSymbols() {
        assertEquals("What's 15% of 80?",
                VoiceCommandService.questionAfterWakeWord("Hey Evie, what's 15% of 80?", WAKE));
    }

    @Test
    public void wakeWordInTheMiddle() {
        assertEquals("Add apples to my shopping list",
                VoiceCommandService.questionAfterWakeWord("OK hey eve add apples to my shopping list", WAKE));
    }

    @Test
    public void onlyTheWakeWord() {
        assertEquals("", VoiceCommandService.questionAfterWakeWord("Hey Eve.", WAKE));
    }

    @Test
    public void noWakeWord() {
        assertNull(VoiceCommandService.questionAfterWakeWord("Evening news please", WAKE));
    }
}
