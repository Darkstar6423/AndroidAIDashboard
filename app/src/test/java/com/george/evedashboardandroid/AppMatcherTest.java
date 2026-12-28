package com.george.evedashboardandroid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** "Launch ..." finds the app the way people say its name. */
public class AppMatcherTest {

    private static final List<AppDrawerAdapter.AppEntry> APPS = new ArrayList<>();
    static {
        for (String label : new String[] {"Calculator", "Calendar", "Disney+", "Google", "Google Chrome",
                "Google Play Store", "Messages", "Pok\u00e9mon GO", "Sleep Cycle", "YouTube", "YouTube Music"}) {
            APPS.add(new AppDrawerAdapter.AppEntry(label, null, null));
        }
    }

    private static final List<String> LAUNCH = ServerSettings.Phrases.LAUNCH.defaults;

    private static String find(String... names) {
        AppDrawerAdapter.AppEntry app = AppMatcher.find(APPS, Arrays.asList(names));
        return app != null ? app.label : null;
    }

    @Test
    public void launchRequests() {
        assertEquals("YouTube", AppMatcher.nameIn("Launch YouTube", LAUNCH));
        assertEquals("sleep cycle", AppMatcher.nameIn("launch sleep cycle", LAUNCH));
        assertNull(AppMatcher.nameIn("Launch", LAUNCH));
        assertNull(AppMatcher.nameIn("Launch.", LAUNCH));
        assertNull(AppMatcher.nameIn("When is the next rocket launch today", LAUNCH));
        assertNull(AppMatcher.nameIn("Launching soon", LAUNCH));
    }

    @Test
    public void customLaunchPhrases() {
        List<String> custom = Arrays.asList("Open", "open up", "...");
        assertEquals("Maps", AppMatcher.nameIn("Open Maps", custom));
        assertEquals("Maps", AppMatcher.nameIn("open up Maps", custom));
        assertNull(AppMatcher.nameIn("launch Maps", custom));
        assertNull(AppMatcher.nameIn("Opening Maps", custom));
    }

    @Test
    public void sameName() {
        assertEquals("YouTube", find("you tube."));
        assertEquals("YouTube Music", find("YouTube music"));
        assertEquals("Pok\u00e9mon GO", find("pokemon go"));
        assertEquals("Disney+", find("Disney Plus"));
        assertEquals("Calculator", find("the calculator app"));
    }

    @Test
    public void partOfTheName() {
        assertEquals("Google Chrome", find("chrome"));
        assertEquals("Google Play Store", find("play store"));
        assertEquals("Calendar", find("google calendar"));
    }

    @Test
    public void laterGuessesCount() {
        assertEquals("Messages", find("massages", "messages"));
        // An exact name in a later guess beats a partial one in an earlier guess.
        assertEquals("YouTube", find("music", "youtube"));
    }

    @Test
    public void unknownApp() {
        assertNull(find("google docs"));
        assertNull(find("calc"));
    }
}
