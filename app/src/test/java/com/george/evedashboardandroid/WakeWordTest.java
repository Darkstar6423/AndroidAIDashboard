package com.george.evedashboardandroid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

/** The question sent to Open WebUI keeps the recognizer's wording, minus the wake word. */
public class WakeWordTest {

    @Test
    public void keepsCapitalsAndSymbols() {
        assertEquals("What's 15% of 80?",
                VoiceCommandService.questionAfterWakeWord("Hey Evie, what's 15% of 80?"));
    }

    @Test
    public void wakeWordInTheMiddle() {
        assertEquals("Add apples to my shopping list",
                VoiceCommandService.questionAfterWakeWord("OK hey eve add apples to my shopping list"));
    }

    @Test
    public void onlyTheWakeWord() {
        assertEquals("", VoiceCommandService.questionAfterWakeWord("Hey Eve."));
    }

    @Test
    public void noWakeWord() {
        assertNull(VoiceCommandService.questionAfterWakeWord("Evening news please"));
    }
}
