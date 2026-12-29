package com.george.evedashboardandroid;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.format.DateFormat;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Foreground service that listens to the microphone continuously and runs voice commands.
 *
 * Speech is turned into text by the system {@link SpeechRecognizer}, which is restarted after every
 * result so it keeps listening. Each piece of text is matched against {@link #COMMANDS}.
 *
 * Built for a dedicated tablet: it is always on (the dashboard starts it whenever it is shown,
 * and there is no off switch), and it mutes the streams the recognizer beeps on while listening.
 * Those streams are unmuted while {@link #speak} talks, and listening pauses during speech so the
 * recognizer does not hear the tablet's own voice.
 *
 * To add a command: add an entry to {@link #COMMANDS} below, its phrases to
 * {@link ServerSettings.Phrases}, and a box for them to the Voice settings page. The exceptions are
 * "launch &lt;app&gt;" and "video call"/"voice call &lt;contact&gt;", which have to pick out the
 * name: see {@link #namesAfter}.
 */
public class VoiceCommandService extends Service {

    private static final String TAG = "VoiceCommandService";

    // ------------------------------------------------------------------ configuration

    /**
     * Saying one of the wake phrases (Settings › Voice; {@link ServerSettings.Phrases#WAKE}
     * until changed) always wakes the screen. What is said after it is then:
     * - run as a command if it matches one ("hey eve, what time is it"), or
     * - otherwise sent to Open WebUI as a question, and the answer is read aloud.
     * Saying only the wake word makes EVE beep as soon as it is listening, and treat the next
     * sentence the same way.
     *
     * Conversation mode: after reading an answer, EVE beeps and for the "Follow-up listening"
     * seconds in Settings › Open WebUI (default 15; 0 turns it off) takes the next sentence as a follow-up in the same chat, no wake word needed. Commands still
     * work in it. After that window, the chat stays on screen but needs the wake word again.
     * "Sleep" (or the chat window's close button) ends it all.
     *
     * REQUIRE_WAKE_WORD decides what happens to commands said WITHOUT a wake word: false runs them
     * anyway ("what time is it" alone works), true ignores them.
     *
     * Wake words are matched ignoring case and punctuation. The recognizer often hears "Eve" as
     * "Evie" or "Eva", hence the extra spellings.
     */
    private static final boolean REQUIRE_WAKE_WORD = false;

    /**
     * Use Google's on-device speech model instead of its online one. On-device keeps audio on the
     * tablet but is noticeably less accurate for free-form questions.
     */
    private static final boolean PREFER_OFFLINE_RECOGNITION = false;

    /**
     * How much silence ends a sentence. Longer lets you pause mid-sentence without being cut off,
     * at the cost of a slower reply. Recognizers treat these as hints, not rules.
     */
    private static final long END_OF_SPEECH_SILENCE_MS = 2_000L;
    private static final long POSSIBLY_DONE_SILENCE_MS = 1_500L;

    /** How long to wait before listening again after an error, so a broken recognizer doesn't spin. */
    private static final long RESTART_DELAY_MS = 500L;
    private static final long ERROR_RESTART_DELAY_MS = 2_000L;

    /** Listening pauses during calls. How often to check if one is over, and how long one may take to start. */
    private static final long CALL_CHECK_MS = 2_000L;
    private static final long CALL_START_MS = WhatsAppCaller.TIMEOUT_MS + 5_000L;

    /**
     * Streams muted while listening, to silence the recognizer's start/stop beeps. Recent Google
     * recognizers beep on MUSIC; older ones on NOTIFICATION or SYSTEM. Note this also silences
     * media and notification sounds on the tablet while listening.
     */
    private static final int[] BEEP_STREAMS = {
            AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION, AudioManager.STREAM_SYSTEM};

    // ------------------------------------------------------------------ commands

    /** What a command does. Runs on the main thread; {@code heard} is the full recognized text. */
    public interface Action {
        void run(VoiceCommandService service, String heard);
    }

    /** Where the phrases come from: {@link ServerSettings#getPhrases}, or fixed ones in tests. */
    interface PhraseSource {
        List<String> get(ServerSettings.Phrases which);
    }

    /**
     * One voice command: a name (for display/logs), the phrases that trigger it, and its action.
     * The phrases and their defaults are in {@link ServerSettings.Phrases}; the user can change
     * them in Settings › Voice.
     * {@code wakeFirst} says whether a wake word before it turns the screen on first; false for
     * commands like "sleep" where that would fight the action.
     */
    public static final class Command {
        public final String name;
        public final ServerSettings.Phrases phrases;
        public final boolean wakeFirst;
        public final Action action;

        public Command(String name, ServerSettings.Phrases phrases, Action action) {
            this(name, phrases, true, action);
        }

        public Command(String name, ServerSettings.Phrases phrases, boolean wakeFirst, Action action) {
            this.name = name;
            this.phrases = phrases;
            this.wakeFirst = wakeFirst;
            this.action = action;
        }
    }

    /**
     * The command list. Matching is case-insensitive and on whole words; the first command with a
     * phrase found anywhere in the sentence wins, so put more specific phrases first.
     */
    public static final List<Command> COMMANDS = Collections.unmodifiableList(Arrays.asList(

            new Command("Sleep",
                    ServerSettings.Phrases.SLEEP,
                    false,
                    (s, heard) -> s.goToSleep()),

            // The tablet's own calendar app (the default one, if there are several).
            new Command("Show calendar",
                    ServerSettings.Phrases.CALENDAR,
                    (s, heard) -> {
                        s.endConversation();
                        MainActivity.openFromVoice(s, Intent.makeMainSelectorActivity(
                                Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    }),

            new Command("Wake screen",
                    ServerSettings.Phrases.DASHBOARD,
                    (s, heard) -> WakeHelper.wakeNow(s)),

            new Command("Open app drawer",
                    ServerSettings.Phrases.APP_DRAWER,
                    (s, heard) -> {
                        WakeHelper.wakeNow(s);
                        s.startActivity(new Intent(s, MainActivity.class)
                                .setAction(MainActivity.ACTION_SHOW_APPS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    }),

            new Command("Tell the time",
                    ServerSettings.Phrases.TIME,
                    (s, heard) -> s.speak("It is "
                            + DateFormat.getTimeFormat(s).format(new Date())))
    ));

    // ------------------------------------------------------------------ status for the UI

    /** Lets the dashboard show what the service is doing. Always called on the main thread. */
    public interface StatusListener {
        void onVoiceStatus(String status);
    }

    private static StatusListener statusListener;
    private static String lastStatus = "";

    /** Set from the activity's onStart, cleared (null) in onStop. */
    public static void setStatusListener(@Nullable StatusListener listener) {
        statusListener = listener;
        if (listener != null && !lastStatus.isEmpty()) listener.onVoiceStatus(lastStatus);
    }

    private static void postStatus(String status) {
        lastStatus = status;
        if (statusListener != null) statusListener.onVoiceStatus(status);
    }

    // ------------------------------------------------------------------ start helper

    private static final String CHANNEL_ID = "voice_listening";
    private static final int NOTIFICATION_ID = 1001;

    /**
     * Starts listening (does nothing if already listening). Must be called while the app is in
     * the foreground: Android 14+ refuses to start a microphone service from the background.
     */
    public static void start(Context context) {
        ContextCompat.startForegroundService(context, new Intent(context, VoiceCommandService.class));
    }

    // ------------------------------------------------------------------ service

    private final Handler main = new Handler(Looper.getMainLooper());
    /** Separate from {@link #main}, whose callbacks the listening loop clears. */
    private final Handler sleepHandler = new Handler(Looper.getMainLooper());
    private SpeechRecognizer recognizer;
    private Intent recognizerIntent;
    private TextToSpeech tts;
    private boolean ttsReady;
    private boolean running;
    private boolean speaking;
    private boolean beepsMuted;
    private AudioManager audio;
    /** Id of the last piece of the current speech; listening resumes once it has been spoken. */
    private String lastUtteranceId;
    private int utteranceCount;

    private ServerSettings serverSettings;
    private OpenWebUiClient chat;
    /** Waiting for Open WebUI to answer: listening is paused meanwhile. */
    private boolean thinking;
    /** Only the wake word was said: the next sentence is the question. */
    private boolean awaitingQuestion;
    /** An answer was just read in conversation mode: beep when the microphone is live again. */
    private boolean cueFollowUp;
    /** Follow-ups without the wake word are taken until this time (elapsedRealtime). */
    private long followUpUntil;
    /** A call was just requested: don't listen until this time (elapsedRealtime). */
    private long callStartingUntil;

    @Override
    public void onCreate() {
        super.onCreate();
        audio = getSystemService(AudioManager.class);
        serverSettings = new ServerSettings(this);
        chat = new OpenWebUiClient(serverSettings);

        tts = new TextToSpeech(this, status -> ttsReady = status == TextToSpeech.SUCCESS);
        tts.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build());
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String utteranceId) {}
            @Override public void onDone(String utteranceId) { main.post(() -> spoke(utteranceId)); }
            @Override public void onError(String utteranceId) { main.post(() -> spoke(utteranceId)); }
        });

        recognizerIntent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, PREFER_OFFLINE_RECOGNITION)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                        END_OF_SPEECH_SILENCE_MS)
                .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                        POSSIBLY_DONE_SILENCE_MS)
                .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0;
            ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), type);
        } catch (Exception e) {
            // Typically: mic permission missing, or started from the background on Android 14+.
            Log.w(TAG, "Could not start as a foreground service", e);
            postStatus(getString(R.string.voice_status_error, e.getClass().getSimpleName()));
            stopSelf();
            return START_NOT_STICKY;
        }

        if (!running) {
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                postStatus(getString(R.string.voice_status_unavailable));
                stopSelf();
                return START_NOT_STICKY;
            }
            running = true;
            createRecognizer();
            listen();
        }
        // Sticky: if Android kills the service it tries to restart it. On Android 14+ that restart
        // is refused (background microphone start), and the dashboard restarts it when next shown.
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        main.removeCallbacksAndMessages(null);
        sleepHandler.removeCallbacksAndMessages(null);
        setBeepsMuted(false);
        if (chat != null) chat.cancel();
        ChatSession.get().cancelWaiting();
        if (recognizer != null) {
            recognizer.destroy();
            recognizer = null;
        }
        if (tts != null) {
            tts.shutdown();
            tts = null;
        }
        postStatus(getString(R.string.voice_status_off));
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    // ------------------------------------------------------------------ recognition loop

    private void createRecognizer() {
        if (recognizer != null) recognizer.destroy();
        recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(listener);
    }

    private void listen() {
        if (!running || speaking || thinking || recognizer == null) return;
        if (inCall()) {
            // Leave the microphone to the call, and don't act on what is said in it.
            setBeepsMuted(false);
            postStatus(getString(R.string.voice_status_in_call));
            scheduleListen(CALL_CHECK_MS, false);
            return;
        }
        setBeepsMuted(true);
        try {
            recognizer.startListening(recognizerIntent);
            postStatus(getString(R.string.voice_status_listening));
        } catch (Exception e) {
            Log.w(TAG, "startListening failed", e);
            scheduleListen(ERROR_RESTART_DELAY_MS, true);
        }
    }

    private void scheduleListen(long delayMs, boolean recreate) {
        main.removeCallbacksAndMessages(null);
        main.postDelayed(() -> {
            if (!running) return;
            if (recreate) createRecognizer();
            listen();
        }, delayMs);
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override
        public void onResults(Bundle results) {
            ArrayList<String> texts = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            if (texts != null) handleCandidates(texts);
            // If a command started speaking or a question was sent, listening resumes after the
            // answer has been spoken instead.
            // Waiting for the question after the wake word: listen again at once, so its first
            // words aren't lost while the recognizer restarts.
            boolean expectingQuestion = awaitingQuestion || inConversation();
            if (!speaking && !thinking) scheduleListen(expectingQuestion ? 0 : RESTART_DELAY_MS, false);
        }

        @Override
        public void onError(int error) {
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    // Silence or noise: the normal case, just listen again. If EVE was waiting
                    // for a question after "Yes?", give up on it.
                    awaitingQuestion = false;
                    if (!speaking && !thinking) scheduleListen(RESTART_DELAY_MS, false);
                    break;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    postStatus(getString(R.string.voice_status_no_permission));
                    stopSelf();
                    break;
                default:
                    // Busy, client, network, server...: rebuild the recognizer and retry.
                    // (Cancelling it to speak or ask also lands here: then wait for that.)
                    Log.d(TAG, "Recognizer error " + error);
                    if (!speaking && !thinking) scheduleListen(ERROR_RESTART_DELAY_MS, true);
                    break;
            }
        }

        @Override
        public void onReadyForSpeech(Bundle params) {
            // The microphone is live now: beep so the user knows to start the question. In
            // conversation mode only once per answer, not every time the recognizer restarts.
            if (awaitingQuestion) {
                playCue();
                postStatus(getString(R.string.voice_status_awaiting));
            } else if (inConversation()) {
                if (cueFollowUp) playCue();
                cueFollowUp = false;
                postStatus(getString(R.string.voice_status_follow_up,
                        serverSettings.getPhrases(ServerSettings.Phrases.SLEEP).get(0)));
            }
        }
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float rmsdB) {}
        @Override public void onBufferReceived(byte[] buffer) {}
        @Override public void onEndOfSpeech() {}
        @Override public void onPartialResults(Bundle partialResults) {}
        @Override public void onEvent(int eventType, Bundle params) {}
    };

    // ------------------------------------------------------------------ matching

    /** The recognizer gives several guesses, best first. Run the first command any guess matches. */
    private void handleCandidates(List<String> candidates) {
        if (candidates.isEmpty()) return;
        // Read each time: changes in settings apply at once.
        PhraseSource settings = serverSettings::getPhrases;
        List<String> wakeWords = settings.get(ServerSettings.Phrases.WAKE);

        // Commands followed by a name go first: it may contain another command ("Sleep Cycle").
        boolean expecting = awaitingQuestion || inConversation();
        for (boolean video : new boolean[] {true, false}) {
            List<String> people = namesAfter(video ? ServerSettings.Phrases.VIDEO_CALL
                    : ServerSettings.Phrases.VOICE_CALL, candidates, settings, expecting);
            if (!people.isEmpty()) {
                call(people, video);
                return;
            }
        }
        List<String> launchNames = namesAfter(ServerSettings.Phrases.LAUNCH, candidates, settings, expecting);
        if (!launchNames.isEmpty()) {
            launchApp(launchNames);
            return;
        }

        // 0. Expecting a question (after the wake word alone, or a follow-up in conversation
        //    mode): this sentence is the request. A wake word in it is ignored.
        if (awaitingQuestion || inConversation()) {
            boolean followUp = !awaitingQuestion;
            awaitingQuestion = false;
            String heard = candidates.get(0);
            // In conversation mode anything heard counts, so skip stray noise ("uh", "a").
            if (followUp && normalize(heard).length() < 2) return;
            if (followUp) Log.i(TAG, "Follow-up \"" + heard + "\"");
            String after = textAfterWakeWord(normalize(heard), wakeWords);
            String original = after != null ? questionAfterWakeWord(heard, wakeWords) : null;
            String request = after == null ? heard : (original != null ? original : after);
            if (request.trim().isEmpty()) {
                awaitingQuestion = true; // only the wake word again: keep waiting
                return;
            }
            Command command = match(normalize(request), settings);
            if (command != null) run(command, heard);
            else ask(request);
            return;
        }

        // 1. A wake word in any guess: wake the screen, then a command or a question after it.
        for (String candidate : candidates) {
            String after = textAfterWakeWord(normalize(candidate), wakeWords);
            if (after == null) continue;

            Log.i(TAG, "Wake word in \"" + candidate + "\"");
            Command command = after.isEmpty() ? null : match(after, settings);
            if (command == null || command.wakeFirst) WakeHelper.wakeNow(this);
            if (command != null) {
                run(command, candidate);
            } else if (!after.isEmpty()) {
                String original = questionAfterWakeWord(candidate, wakeWords);
                ask(original != null && !original.isEmpty() ? original : after);
            } else {
                // Only the wake word: the next sentence is the question. onResults restarts the
                // recognizer at once and onReadyForSpeech beeps when it is listening.
                awaitingQuestion = true;
            }
            return;
        }

        // 2. No wake word: run a command on its own, unless a wake word is required.
        if (!REQUIRE_WAKE_WORD) {
            for (String candidate : candidates) {
                Command command = match(normalize(candidate), settings);
                if (command != null) {
                    run(command, candidate);
                    return;
                }
            }
        }

        if (!candidates.isEmpty()) {
            postStatus(getString(R.string.voice_status_heard, candidates.get(0)));
        }
    }

    /**
     * The names in guesses that say "launch ..." (or "video call ...", by {@code which}) right
     * after a wake word, or on their own if {@code expecting} (the wake word was just said, or
     * this is a follow-up). Without a wake word it is ignored, so talk in the room doesn't open
     * apps or call people. A sentence that is exactly
     * another command's phrase is left to that command, so "open" can be a launch phrase
     * without breaking "open apps".
     */
    static List<String> namesAfter(ServerSettings.Phrases which, List<String> candidates,
                                   PhraseSource settings, boolean expecting) {
        List<String> names = new ArrayList<>();
        for (String candidate : candidates) {
            String request = questionAfterWakeWord(candidate, settings.get(ServerSettings.Phrases.WAKE));
            if (request == null && expecting) request = candidate;
            if (request == null || isCommandPhrase(request, settings)) continue;
            String name = AppMatcher.nameIn(request, settings.get(which));
            if (name != null) names.add(name);
        }
        return names;
    }

    private static boolean isCommandPhrase(String request, PhraseSource settings) {
        String r = normalize(request);
        for (Command command : COMMANDS) {
            for (String phrase : settings.get(command.phrases)) {
                if (r.equals(normalize(phrase))) return true;
            }
        }
        return false;
    }

    /** The "launch" command: opens the app through the dashboard, which handles pinning and the lock screen. */
    private void launchApp(List<String> names) {
        Log.i(TAG, "Launch " + names);
        // What the app plays or people say while using it isn't a follow-up question.
        endConversation();
        postStatus(getString(R.string.voice_status_launching, names.get(0)));
        // Listing the apps can be slow, so not on the main thread.
        new Thread(() -> {
            AppDrawerAdapter.AppEntry app = AppMatcher.find(AppDrawerAdapter.loadApps(this), names);
            sleepHandler.post(() -> {
                if (!running) return;
                if (app != null) MainActivity.openFromVoice(this, MainActivity.launchIntent(app.component));
                else speak("I couldn't find an app called " + names.get(0) + ".");
            });
        }, "launch-app").start();
    }

    /** The "video call" and "voice call" commands: calls a contact with WhatsApp. */
    private void call(List<String> names, boolean video) {
        endConversation();
        if (!WhatsAppContacts.isAllowed(this)) {
            speak("I'm not allowed to make calls yet. Approve WhatsApp calls in settings, permissions.");
            return;
        }
        postStatus(getString(R.string.voice_status_calling, names.get(0)));
        new Thread(() -> {
            List<WhatsAppContacts.Entry> everyone;
            List<WhatsAppContacts.Entry> found;
            try {
                everyone = WhatsAppContacts.load(this, video);
                // WhatsApp made no call entries: go by phone number.
                if (everyone.isEmpty()) everyone = WhatsAppContacts.loadPhones(this);
                found = WhatsAppContacts.find(everyone, names);
            } catch (Exception e) {
                Log.w(TAG, "Could not prepare the call", e);
                sleepHandler.post(() -> {
                    if (running) speak("Something went wrong preparing the call.");
                });
                return;
            }
            boolean none = everyone.isEmpty();
            startCall(names, video, none, found);
        }, "whatsapp-call").start();
    }

    /** Second half of {@link #call}, from its thread: calls the person found, or says why not. */
    private void startCall(List<String> names, boolean video, boolean none, List<WhatsAppContacts.Entry> found) {
        sleepHandler.post(() -> {
            if (!running) return;
            if (found.size() == 1) {
                // Keep quiet while WhatsApp starts; after that the audio mode shows the call.
                callStartingUntil = SystemClock.elapsedRealtime() + CALL_START_MS;
                if (recognizer != null) recognizer.cancel();
                scheduleListen(0, false);
                WhatsAppContacts.Entry person = found.get(0);
                if (person.number == null) {
                    MainActivity.openFromVoice(this, WhatsAppContacts.callIntent(person, video));
                    return;
                }
                boolean pressing = WhatsAppCaller.request(person.name, person.number, video, reason -> {
                    if (!running) return;
                    callStartingUntil = 0;
                    if (!inCall()) speak(reason);
                });
                MainActivity.openFromVoice(this, WhatsAppContacts.chatIntent(person));
                if (!pressing) {
                    callStartingUntil = 0;
                    speak("I'm opening the chat. To let me press the call button too, "
                            + "turn that on in settings, permissions.");
                }
            } else if (none) {
                speak("I can't see any contacts with a phone number on this tablet.");
            } else if (found.isEmpty()) {
                speak("I couldn't find " + names.get(0) + " in your contacts.");
            } else {
                speak("I found more than one match: " + found.get(0).name + " and " + found.get(1).name
                        + (found.size() > 2 ? ", and others" : "") + ". Please try again with the full name.");
            }
        });
    }

    private void endConversation() {
        awaitingQuestion = false;
        cueFollowUp = false;
        followUpUntil = 0;
    }

    /** A call (WhatsApp, phone, ...) is ringing, in progress, or being started by {@link #call}. */
    private boolean inCall() {
        if (SystemClock.elapsedRealtime() < callStartingUntil) return true;
        int mode = audio != null ? audio.getMode() : AudioManager.MODE_NORMAL;
        return mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_IN_CALL
                || mode == AudioManager.MODE_RINGTONE;
    }

    /** Sends a question to Open WebUI; listening pauses until the answer has been read out. */
    private void ask(String question) {
        Log.i(TAG, "Asking Open WebUI: " + question);
        thinking = true;
        main.removeCallbacksAndMessages(null);
        if (recognizer != null) recognizer.cancel();
        postStatus(getString(R.string.voice_status_thinking, question));
        ChatSession.get().addQuestion(question);

        chat.ask(question, new OpenWebUiClient.Result() {
            @Override
            public void onAnswer(String spokenText, String markdown) {
                thinking = false;
                postStatus(getString(R.string.voice_status_answered, question));
                // Show the chat (it keeps the screen on until "sleep"), then read the answer.
                ChatSession.get().setAnswer(markdown);
                WakeHelper.wakeNow(VoiceCommandService.this);
                if (!speak(spokenText)) scheduleListen(RESTART_DELAY_MS, false);
            }

            @Override
            public void onError(String spokenMessage, String detail) {
                thinking = false;
                ChatSession.get().setError(spokenMessage);
                Log.w(TAG, "Open WebUI: " + detail);
                postStatus(getString(R.string.voice_status_chat_error, detail));
                if (!speak(spokenMessage)) scheduleListen(RESTART_DELAY_MS, false);
            }
        });
    }

    /** The "sleep" command: close the chat, end the conversation, turn the screen off. */
    private void goToSleep() {
        endConversation();
        ChatSession.get().close();
        if (chat != null) chat.reset();
        ChatSession.get().cancelWaiting();
        // A moment for the dashboard to redraw without the chat before the screen goes off.
        sleepHandler.postDelayed(() -> {
            if (!SleepHelper.sleepNow(this)) {
                speak("I'm not allowed to turn the screen off yet. "
                        + "Approve screen sleep in settings, permissions.");
            }
        }, 300);
    }

    private void run(Command command, String heard) {
        Log.i(TAG, "Heard \"" + heard + "\" -> " + command.name);
        postStatus(getString(R.string.voice_status_command, command.name, heard));
        try {
            command.action.run(this, heard);
        } catch (Exception e) {
            Log.e(TAG, "Command " + command.name + " failed", e);
        }
    }

    @Nullable
    static Command match(String text, PhraseSource settings) {
        String padded = " " + text + " ";
        for (Command command : COMMANDS) {
            for (String phrase : settings.get(command.phrases)) {
                String p = normalize(phrase);
                if (!p.isEmpty() && padded.contains(" " + p + " ")) return command;
            }
        }
        return null;
    }

    /**
     * Returns the words after the wake word ("" if nothing followed it), or null if no wake word
     * was said. {@code text} must already be normalized.
     */
    @Nullable
    private static String textAfterWakeWord(String text, List<String> wakeWords) {
        String padded = " " + text + " ";
        for (String wake : wakeWords) {
            String w = normalize(wake);
            if (w.isEmpty()) continue;
            int i = padded.indexOf(" " + w + " ");
            if (i >= 0) return padded.substring(i + w.length() + 1).trim();
        }
        return null;
    }

    /**
     * The words after the wake word in the recognizer's own text, with their capitals and symbols
     * ("Hey Evie, what's 15% of 80?" -> "What's 15% of 80?"). Null if no wake word is found.
     */
    @Nullable
    static String questionAfterWakeWord(String heard, List<String> wakeWords) {
        for (String wake : wakeWords) {
            String[] words = normalize(wake).split(" ");
            if (words.length == 0 || words[0].isEmpty()) continue;
            StringBuilder regex = new StringBuilder("(?is)(?<![\\p{L}\\d])");
            for (int i = 0; i < words.length; i++) {
                if (i > 0) regex.append("[\\s,.!?;:'\"-]+");
                regex.append(Pattern.quote(words[i]));
            }
            regex.append("(?![\\p{L}\\d])[\\s,.!?;:-]*(.*)");
            Matcher m = Pattern.compile(regex.toString()).matcher(heard);
            if (m.find()) {
                String rest = m.group(1).trim();
                if (rest.isEmpty()) return rest;
                return Character.toUpperCase(rest.charAt(0)) + rest.substring(1);
            }
        }
        return null;
    }

    /** A short beep: "listening for your question". On the alarm stream, which isn't muted. */
    private void playCue() {
        try {
            ToneGenerator tone = new ToneGenerator(AudioManager.STREAM_ALARM, 60);
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150);
            main.postDelayed(tone::release, 400);
        } catch (RuntimeException e) {
            Log.w(TAG, "Cue tone failed", e);
        }
    }

    /** Lower case, apostrophes kept ("what's"), other punctuation turned into spaces. */
    private static String normalize(String s) {
        return s.toLowerCase(Locale.ROOT)
                .replace('\u2019', '\'') // curly apostrophe, as some keyboards type it
                .replaceAll("[^a-z0-9' ]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    // ------------------------------------------------------------------ helpers for commands

    /**
     * Speaks text out loud. Safe to call from a command's action. Listening pauses until it has
     * finished, and the muted streams are turned back on so the speech can be heard.
     * Returns false (and changes nothing) if text-to-speech isn't ready or the text is empty.
     */
    public boolean speak(String text) {
        if (tts == null || !ttsReady || text.trim().isEmpty()) return false;
        speaking = true;
        main.removeCallbacksAndMessages(null);
        if (recognizer != null) recognizer.cancel();
        setBeepsMuted(false);

        // Long answers are queued in pieces: the engine has a maximum length per call.
        List<String> pieces = splitForSpeech(text, TextToSpeech.getMaxSpeechInputLength() - 100);
        int batch = ++utteranceCount;
        for (int i = 0; i < pieces.size(); i++) {
            String id = "speech-" + batch + "-" + i;
            lastUtteranceId = id;
            int mode = i == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            if (tts.speak(pieces.get(i), mode, null, id) != TextToSpeech.SUCCESS) {
                doneSpeaking();
                break;
            }
        }
        return true;
    }

    /** One piece finished; resume listening only after the last piece of the latest speech. */
    private void spoke(String utteranceId) {
        if (utteranceId != null && utteranceId.equals(lastUtteranceId)) doneSpeaking();
    }

    /** Splits text into pieces no longer than {@code max}, preferably at sentence ends. */
    private static List<String> splitForSpeech(String text, int max) {
        List<String> pieces = new ArrayList<>();
        String rest = text.trim();
        while (rest.length() > max) {
            int cut = Math.max(rest.lastIndexOf(". ", max), rest.lastIndexOf("? ", max));
            cut = Math.max(cut, rest.lastIndexOf("! ", max));
            if (cut <= 0) cut = rest.lastIndexOf(' ', max);
            if (cut <= 0) cut = max - 1;
            pieces.add(rest.substring(0, cut + 1).trim());
            rest = rest.substring(cut + 1).trim();
        }
        if (!rest.isEmpty()) pieces.add(rest);
        return pieces;
    }

    private void doneSpeaking() {
        if (!speaking) return;
        speaking = false;
        int followUpSeconds = serverSettings.getFollowUpSeconds(); // read each time: changes apply at once
        if (ChatSession.get().isVisible() && followUpSeconds > 0) {
            // Answer read: take follow-ups for a while, listen at once, and beep when ready.
            followUpUntil = SystemClock.elapsedRealtime() + followUpSeconds * 1000L;
            cueFollowUp = true;
            scheduleListen(0, false);
        } else {
            scheduleListen(RESTART_DELAY_MS, false);
        }
    }

    /**
     * Conversation mode: the chat window is open and an answer was read less than
     * the follow-up time ago, so sentences are follow-up questions.
     */
    private boolean inConversation() {
        return ChatSession.get().isVisible() && SystemClock.elapsedRealtime() < followUpUntil;
    }

    /**
     * Mutes or unmutes {@link #BEEP_STREAMS}. Some devices refuse to mute the notification stream
     * (it can count as changing Do Not Disturb), so each stream is tried on its own.
     */
    private void setBeepsMuted(boolean mute) {
        if (audio == null || beepsMuted == mute) return;
        beepsMuted = mute;
        int direction = mute ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE;
        for (int stream : BEEP_STREAMS) {
            try {
                audio.adjustStreamVolume(stream, direction, 0);
            } catch (SecurityException e) {
                Log.d(TAG, "Cannot " + (mute ? "mute" : "unmute") + " stream " + stream, e);
            }
        }
    }

    private Notification buildNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL_ID, getString(R.string.voice_channel_name), NotificationManager.IMPORTANCE_LOW));
        }

        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(getString(R.string.voice_notification_title))
                .setContentText(getString(R.string.voice_notification_text))
                .setContentIntent(open)
                .setOngoing(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build();
    }
}
