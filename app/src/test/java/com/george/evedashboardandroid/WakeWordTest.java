package com.george.evedashboardandroid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

/** The question sent to Open WebUI keeps the recognizer's wording, minus the wake word. */
public class WakeWordTest {

    private static final List<String> WAKE = ServerSettings.Phrases.WAKE.defaults;
    private static final VoiceCommandService.PhraseSource DEFAULTS = which -> which.defaults;

    /** The defaults, except for one command. */
    private static VoiceCommandService.PhraseSource with(ServerSettings.Phrases changed, String... phrases) {
        return which -> which == changed ? Arrays.asList(phrases) : which.defaults;
    }

    @Test
    public void wakePhrasesFromSettingsText() {
        // Trimmed, blank lines and repeats (any case) dropped, commas also separate.
        assertEquals(Arrays.asList("Hey Eve", "Computer", "OK Jarvis"),
                ServerSettings.parsePhrases(" Hey Eve \n\nComputer\ncomputer, OK   Jarvis,hey eve"));
    }

    @Test
    public void customWakePhrase() {
        assertEquals("Lights on", VoiceCommandService.questionAfterWakeWord(
                "Okay computer, lights on", Arrays.asList("okay computer")));
    }

    @Test
    public void defaultSleepPhrases() {
        for (String heard : Arrays.asList("sleep", "please go to sleep", "stop")) {
            assertEquals("Sleep",
                    VoiceCommandService.match(heard, DEFAULTS).name);
        }
    }

    @Test
    public void customSleepPhrasesReplaceTheDefaults() {
        VoiceCommandService.PhraseSource custom = with(ServerSettings.Phrases.SLEEP, "Good night!", "...");
        assertEquals("Sleep", VoiceCommandService.match("good night eve", custom).name);
        assertNull(VoiceCommandService.match("stop", custom));
        assertNull(VoiceCommandService.match("", custom));
        assertEquals("Tell the time", VoiceCommandService.match("what time is it", custom).name);
    }

    @Test
    public void launchNeedsTheWakeWord() {
        assertEquals(Arrays.asList("YouTube", "Sleep Cycle"), VoiceCommandService.namesAfter(ServerSettings.Phrases.LAUNCH, 
                Arrays.asList("Hey Eve, launch YouTube", "launch it", "hey evie launch Sleep Cycle"), DEFAULTS, false));
        // Right after the wake word was said on its own.
        assertEquals(Arrays.asList("YouTube"),
                VoiceCommandService.namesAfter(ServerSettings.Phrases.LAUNCH, Arrays.asList("launch YouTube"), DEFAULTS, true));
    }

    @Test
    public void customCommandPhrases() {
        VoiceCommandService.PhraseSource custom = with(ServerSettings.Phrases.TIME, "What\u2019s the clock say");
        assertEquals("Tell the time", VoiceCommandService.match("what's the clock say", custom).name);
        assertNull(VoiceCommandService.match("what time is it", custom));
        assertEquals("Show calendar", VoiceCommandService.match("show me my calendar", custom).name);
    }

    @Test
    public void launchPhraseLeavesOtherCommandsAlone() {
        VoiceCommandService.PhraseSource custom = with(ServerSettings.Phrases.LAUNCH, "Open");
        assertEquals(Arrays.asList(), VoiceCommandService.namesAfter(ServerSettings.Phrases.LAUNCH, 
                Arrays.asList("Hey Eve, open apps"), custom, false));
        assertEquals(Arrays.asList("YouTube"), VoiceCommandService.namesAfter(ServerSettings.Phrases.LAUNCH, 
                Arrays.asList("Hey Eve, open YouTube"), custom, false));
    }

    @Test
    public void callsNeedTheWakeWord() {
        List<String> heard = Arrays.asList("Hey Eve, video call John Smith", "video call Jon");
        assertEquals(Arrays.asList("John Smith"), VoiceCommandService.namesAfter(
                ServerSettings.Phrases.VIDEO_CALL, heard, DEFAULTS, false));
        assertEquals(Arrays.asList(), VoiceCommandService.namesAfter(
                ServerSettings.Phrases.VOICE_CALL, heard, DEFAULTS, false));
        assertEquals(Arrays.asList("Mum"), VoiceCommandService.namesAfter(
                ServerSettings.Phrases.VOICE_CALL, Arrays.asList("voice call Mum"), DEFAULTS, true));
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
