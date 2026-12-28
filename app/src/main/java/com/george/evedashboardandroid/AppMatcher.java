package com.george.evedashboardandroid;

import androidx.annotation.Nullable;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Understands "launch &lt;app name&gt;" and finds the installed app that was meant. */
final class AppMatcher {

    private AppMatcher() {}

    /**
     * The app name in "launch ...", or null if the request doesn't start with a launch phrase
     * followed by something. The longest phrase wins ("open up maps": "open up", not "open").
     */
    @Nullable
    static String nameIn(String request, List<String> launchPhrases) {
        String name = null;
        for (String phrase : launchPhrases) {
            StringBuilder regex = new StringBuilder("(?isu)^[^\\p{L}\\d]*");
            boolean any = false;
            for (String word : phrase.split("[^\\p{L}\\d]+")) {
                if (word.isEmpty()) continue;
                regex.append(Pattern.quote(word)).append("[^\\p{L}\\d]+");
                any = true;
            }
            if (!any) continue;
            Matcher m = Pattern.compile(regex + "([\\p{L}\\d].*)$").matcher(request);
            if (m.matches() && (name == null || m.group(1).length() < name.length())) name = m.group(1);
        }
        return name != null ? name.trim() : null;
    }

    /**
     * The app that best fits any of the names (the recognizer's guesses, best first), or null.
     * Tried in order, each for all guesses before the next:
     * 1. the same name, ignoring case, accents, spaces and punctuation ("you tube" = YouTube);
     * 2. part of an app's name, in whole words ("chrome" = Google Chrome), shortest name first;
     * 3. an app's name with words before it ("google calendar" = Calendar), longest name first.
     */
    @Nullable
    static AppDrawerAdapter.AppEntry find(List<AppDrawerAdapter.AppEntry> apps, List<String> names) {
        for (String name : names) {
            String full = words(name);
            String said = spoken(name);
            for (AppDrawerAdapter.AppEntry app : apps) {
                String label = words(app.label).replace(" ", "");
                if (label.isEmpty()) continue;
                if (label.equals(full.replace(" ", "")) || label.equals(said.replace(" ", ""))) return app;
            }
        }
        for (String name : names) {
            String said = spoken(name);
            if (said.isEmpty()) continue;
            AppDrawerAdapter.AppEntry best = null;
            for (AppDrawerAdapter.AppEntry app : apps) {
                if ((" " + words(app.label) + " ").contains(" " + said + " ")
                        && (best == null || app.label.length() < best.label.length())) best = app;
            }
            if (best != null) return best;
        }
        for (String name : names) {
            String said = spoken(name);
            AppDrawerAdapter.AppEntry best = null;
            for (AppDrawerAdapter.AppEntry app : apps) {
                String label = words(app.label);
                if (!label.isEmpty() && said.endsWith(" " + label)
                        && (best == null || app.label.length() > best.label.length())) best = app;
            }
            if (best != null) return best;
        }
        return null;
    }

    /** What was said without the extras in "launch the ... app". */
    private static String spoken(String name) {
        return words(name).replaceFirst("^(the|my) ", "").replaceFirst(" (app|application)$", "");
    }

    /** Lower-case words without accents, separated by single spaces. */
    private static String words(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replace("&", " and ")
                .replace("+", " plus ")
                .replaceAll("['\u2019]", "")
                .replaceAll("[^\\p{L}\\d]+", " ")
                .trim();
    }
}
