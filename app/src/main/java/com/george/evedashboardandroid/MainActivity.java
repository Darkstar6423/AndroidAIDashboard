package com.george.evedashboardandroid;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.PowerManager;
import android.net.Uri;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.GridView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.GravityCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.drawerlayout.widget.DrawerLayout;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    /** Intent action used by VoiceCommandService to open the app drawer. */
    public static final String ACTION_SHOW_APPS = "com.george.evedashboardandroid.SHOW_APPS";
    /** Opens the month calendar (same as the "calendar" voice command). */
    public static final String ACTION_SHOW_CALENDAR = "com.george.evedashboardandroid.SHOW_CALENDAR";

    private static final long TEST_WAKE_DELAY_MS = 10_000L;

    /** Screen turns off after this long without a touch or a voice command. */
    private static final long SLEEP_AFTER_MS = 8_000L;

    private TextView micStatus;
    private TextView homeStatus;
    private Button micButton;
    private Button homeButton;
    private TextView voiceStatus;
    private TextView batteryStatus;
    private Button batteryButton;
    /** Set by {@link #launchFromVoice}, for the next onResume. Main thread only. */
    private static ComponentName voiceLaunch;
    private static long voiceLaunchTime;
    /** If the dashboard couldn't come to the front by then, don't open the app out of the blue. */
    private static final long VOICE_LAUNCH_VALID_MS = 10_000L;

    private boolean askedForNotifications;
    private TextView lockStatus;
    private Button lockButton;
    private TextView pinStatus;
    private Button pinButton;
    private Button appsButton;
    /** Set when a Permissions button unpinned the dashboard to open a system screen. */
    private boolean repinOnReturn;
    /** Pin automatically once per launch (e.g. after a reboot); after that, only via the button. */
    private boolean autoPinTried;
    private View drawer;
    private DrawerLayout settingsDrawer;
    private ChatWindow chatWindow;
    private CalendarWindow calendarWindow;
    private ServerSettingsPages serverPages;
    private TextView settingsTitle;
    private View settingsBack;
    private View settingsScroll;
    private View pageMenu, pagePermissions, pageOpenWebUi, pageWebDav, pageVoice;
    private TextView permissionsSummary, openWebUiSummary, webDavSummary, voiceSummary;
    private AppDrawerAdapter drawerAdapter;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private final ActivityResultLauncher<String> micPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                    // Permanently denied: the only way back is the system settings page.
                    openAppSettings();
                }
                refreshStatus();
            });

    // Android 13+: without this the "listening" notification is hidden (the service still runs).
    private final ActivityResultLauncher<String> notificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {});

    private final ActivityResultLauncher<Intent> sleepAdminLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                    result -> refreshStatus());

    /** Idle timer: sleeps unless the user is in the settings or app drawer. */
    private final Runnable sleepRunnable = () -> {
        boolean busy = (settingsDrawer != null && settingsDrawer.isDrawerOpen(GravityCompat.END))
                || (drawer != null && drawer.getVisibility() == View.VISIBLE)
                // The voice chat keeps the screen on until "sleep" (or its close button).
                || ChatSession.get().keepsScreenOn()
                || CalendarSession.get().isVisible();
        if (busy) scheduleSleep();
        else SleepHelper.sleepNow(this);
    };

    private TextView sleepStatus;
    private Button sleepButton;

    private final ActivityResultLauncher<Intent> homeRoleLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                    result -> refreshStatus());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);
        // Edge to edge: keep the dashboard and the settings panel clear of the system bars.
        View content = findViewById(R.id.content);
        View settingsContent = findViewById(R.id.settings_content);
        int settingsPadding = settingsContent.getPaddingTop();
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            content.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            settingsContent.setPadding(settingsPadding, settingsPadding + bars.top,
                    settingsPadding + bars.right, settingsPadding + bars.bottom);
            return insets;
        });

        // Manifest attributes already do this; set at runtime too so it is explicit and
        // survives any theme/window changes.
        setShowWhenLocked(true);
        setTurnScreenOn(true);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        micStatus = findViewById(R.id.mic_status);
        homeStatus = findViewById(R.id.home_status);
        micButton = findViewById(R.id.btn_mic);
        homeButton = findViewById(R.id.btn_home);
        drawer = findViewById(R.id.drawer);
        chatWindow = new ChatWindow(this, () -> ChatSession.get().close());
        settingsDrawer = findViewById(R.id.main);
        findViewById(R.id.btn_settings).setOnClickListener(v -> settingsDrawer.openDrawer(GravityCompat.END));
        findViewById(R.id.btn_settings_close).setOnClickListener(v -> closeSettings());
        settingsDrawer.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override
            public void onDrawerOpened(View drawerView) {
                refreshStatus();
            }

            @Override
            public void onDrawerClosed(View drawerView) {
                // Next time it opens, start from the top-level menu.
                showSettingsPage(pageMenu, R.string.settings);
            }
        });

        // Settings pages: the menu, and one submenu per row.
        settingsScroll = findViewById(R.id.settings_panel);
        settingsTitle = findViewById(R.id.settings_title);
        settingsBack = findViewById(R.id.btn_settings_back);
        pageMenu = findViewById(R.id.settings_page_menu);
        pagePermissions = findViewById(R.id.settings_page_permissions);
        pageOpenWebUi = findViewById(R.id.settings_page_openwebui);
        pageWebDav = findViewById(R.id.settings_page_webdav);
        pageVoice = findViewById(R.id.settings_page_voice);
        voiceSummary = findViewById(R.id.menu_voice_summary);
        permissionsSummary = findViewById(R.id.menu_permissions_summary);
        openWebUiSummary = findViewById(R.id.menu_openwebui_summary);
        webDavSummary = findViewById(R.id.menu_webdav_summary);
        // The round icon under the clock: the Open WebUI model's picture.
        ServerSettings serverSettings = new ServerSettings(this);
        ModelIcon modelIcon = new ModelIcon(this, findViewById(R.id.status_icon), serverSettings,
                findViewById(R.id.model_ring_1), findViewById(R.id.model_ring_2));
        modelIcon.refresh();
        serverPages = new ServerSettingsPages(this, serverSettings, modelIcon::refresh);
        calendarWindow = new CalendarWindow(this, new CalDavClient(serverSettings));

        settingsBack.setOnClickListener(v -> showSettingsPage(pageMenu, R.string.settings));
        findViewById(R.id.menu_permissions).setOnClickListener(v ->
                showSettingsPage(pagePermissions, R.string.menu_permissions));
        findViewById(R.id.menu_voice).setOnClickListener(v -> {
            serverPages.load();
            showSettingsPage(pageVoice, R.string.menu_voice);
        });
        findViewById(R.id.menu_openwebui).setOnClickListener(v -> {
            serverPages.load();
            showSettingsPage(pageOpenWebUi, R.string.menu_openwebui);
        });
        findViewById(R.id.menu_webdav).setOnClickListener(v -> {
            serverPages.load();
            showSettingsPage(pageWebDav, R.string.menu_webdav);
        });
        voiceStatus = findViewById(R.id.voice_status);
        batteryStatus = findViewById(R.id.battery_status);
        batteryButton = findViewById(R.id.btn_battery);
        batteryButton.setOnClickListener(v -> openSystemScreen(this::requestNoBatteryOptimization));
        sleepStatus = findViewById(R.id.sleep_status);
        sleepButton = findViewById(R.id.btn_sleep);
        sleepButton.setOnClickListener(v -> openSystemScreen(() ->
                sleepAdminLauncher.launch(SleepHelper.requestIntent(this))));
        lockStatus = findViewById(R.id.lock_status);
        lockButton = findViewById(R.id.btn_lock);
        lockButton.setOnClickListener(v -> openSystemScreen(() ->
                startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS))));
        pinStatus = findViewById(R.id.pin_status);
        pinButton = findViewById(R.id.btn_pin);
        pinButton.setOnClickListener(v -> pinDashboard());

        micButton.setOnClickListener(v -> openSystemScreen(() ->
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)));
        homeButton.setOnClickListener(v -> openSystemScreen(this::requestHomeRole));
        findViewById(R.id.btn_wake_test).setOnClickListener(v -> {
            closeSettings();
            WakeHelper.wakeAfter(this, TEST_WAKE_DELAY_MS);
            Toast.makeText(this, R.string.wake_test_toast, Toast.LENGTH_LONG).show();
        });
        appsButton = findViewById(R.id.btn_apps);
        appsButton.setOnClickListener(v -> {
            closeSettings();
            showDrawer(true);
        });

        GridView grid = findViewById(R.id.app_grid);
        drawerAdapter = new AppDrawerAdapter(this);
        grid.setAdapter(drawerAdapter);
        grid.setOnItemClickListener((parent, view, position, id) ->
                launchApp(drawerAdapter.getItem(position).component));

        // A launcher must not finish on Back; use Back only to close the settings or app drawer.
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (settingsDrawer.isDrawerOpen(GravityCompat.END)) {
                    if (pageMenu.getVisibility() != View.VISIBLE) showSettingsPage(pageMenu, R.string.settings);
                    else closeSettings();
                }
                else if (drawer.getVisibility() == View.VISIBLE) showDrawer(false);
            }
        });

        handleIntent(getIntent());
    }

    @Override
    protected void onStart() {
        super.onStart();
        VoiceCommandService.setStatusListener(status -> voiceStatus.setText(status));
        ChatSession.get().setListener(() -> {
            chatWindow.render();
            scheduleSleep(); // closing the chat starts the idle countdown again
        });
        chatWindow.render();
        CalendarSession.get().setListener(() -> {
            calendarWindow.render();
            scheduleSleep(); // closing the calendar starts the idle countdown again
        });
        calendarWindow.render();
    }

    @Override
    protected void onStop() {
        VoiceCommandService.setStatusListener(null);
        ChatSession.get().setListener(null);
        chatWindow.pause();
        CalendarSession.get().setListener(null);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
        boolean showingPrompt = startVoice();
        ComponentName app = takeVoiceLaunch();
        if (app != null) {
            // Only passing through: unpin if needed, and pin when the user comes back.
            openSystemScreen(() -> launchApp(app));
            scheduleSleep();
            return;
        }
        // Pin once setup is done, and never on top of a permission prompt.
        if (!showingPrompt && !autoPinTried && hasMicPermission() && isDefaultHome() && !isPinned()) {
            autoPinTried = true;
            pinDashboard();
        } else if (repinOnReturn && !showingPrompt && !isPinned()) {
            // Back from a system screen opened by a Permissions button: pin again.
            repinOnReturn = false;
            pinDashboard();
        }
        scheduleSleep();
    }

    @Override
    protected void onPause() {
        // Something else is in front (a system prompt, another app): don't sleep under it.
        main.removeCallbacks(sleepRunnable);
        super.onPause();
    }

    /** Any touch or key press restarts the idle timer. */
    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        scheduleSleep();
    }

    private void scheduleSleep() {
        main.removeCallbacks(sleepRunnable);
        if (SleepHelper.isAllowed(this)) main.postDelayed(sleepRunnable, SLEEP_AFTER_MS);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // The pinning prompt is a system dialog: when it closes, focus returns and the
        // pinned/not pinned state is up to date.
        if (hasFocus) refreshStatus();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
        // Woken by a voice command (or Home pressed): give it the full idle time again.
        scheduleSleep();
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        if (ACTION_SHOW_APPS.equals(intent.getAction())) {
            showDrawer(true);
        } else if (ACTION_SHOW_CALENDAR.equals(intent.getAction())) {
            CalendarSession.get().show();
        } else if (Intent.ACTION_MAIN.equals(intent.getAction())) {
            // Pressing Home while already on the home screen: go back to the plain dashboard.
            closeSettings();
            showDrawer(false);
        }
    }

    private void closeSettings() {
        if (settingsDrawer != null) settingsDrawer.closeDrawer(GravityCompat.END);
    }

    /** Shows one page of the settings drawer (the menu or a submenu) and hides the others. */
    private void showSettingsPage(View page, int titleRes) {
        for (View p : new View[]{pageMenu, pagePermissions, pageOpenWebUi, pageWebDav, pageVoice}) {
            p.setVisibility(p == page ? View.VISIBLE : View.GONE);
        }
        settingsTitle.setText(titleRes);
        settingsBack.setVisibility(page == pageMenu ? View.GONE : View.VISIBLE);
        settingsScroll.scrollTo(0, 0);
        if (page == pageMenu) refreshStatus();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
    }

    // ---------------------------------------------------------------- status

    private void refreshStatus() {
        boolean mic = hasMicPermission();
        micStatus.setText(mic ? R.string.mic_granted : R.string.mic_denied);
        micButton.setVisibility(mic ? View.GONE : View.VISIBLE);

        boolean home = isDefaultHome();
        homeStatus.setText(home ? R.string.home_yes : R.string.home_no);
        homeButton.setVisibility(home ? View.GONE : View.VISIBLE);

        if (!mic) voiceStatus.setText(R.string.voice_needs_mic);

        boolean unrestricted = isIgnoringBatteryOptimizations();
        batteryStatus.setText(unrestricted ? R.string.battery_yes : R.string.battery_no);
        batteryButton.setVisibility(unrestricted ? View.GONE : View.VISIBLE);

        boolean canSleep = SleepHelper.isAllowed(this);
        sleepStatus.setText(canSleep ? R.string.sleep_yes : R.string.sleep_no);
        sleepButton.setVisibility(canSleep ? View.GONE : View.VISIBLE);

        KeyguardManager km = getSystemService(KeyguardManager.class);
        boolean secureLock = km != null && km.isDeviceSecure();
        lockStatus.setText(secureLock ? R.string.lock_secure : R.string.lock_none);
        lockButton.setVisibility(secureLock ? View.VISIBLE : View.GONE);

        boolean pinned = isPinned();
        int needAttention = (mic ? 0 : 1) + (home ? 0 : 1) + (unrestricted ? 0 : 1)
                + (secureLock ? 1 : 0) + (pinned ? 0 : 1) + (canSleep ? 0 : 1);
        permissionsSummary.setText(needAttention == 0
                ? getString(R.string.permissions_all_good)
                : getResources().getQuantityString(R.plurals.permissions_need_attention, needAttention, needAttention));
        openWebUiSummary.setText(serverPages.openWebUiSummary());
        webDavSummary.setText(serverPages.webDavSummary());
        voiceSummary.setText(serverPages.voiceSummary());

        pinStatus.setText(pinned ? R.string.pin_yes : R.string.pin_no);
        pinButton.setVisibility(pinned ? View.GONE : View.VISIBLE);
        // Other apps cannot be opened while pinned, so hide the drawer.
        appsButton.setVisibility(pinned ? View.GONE : View.VISIBLE);
        if (pinned && drawer.getVisibility() == View.VISIBLE) showDrawer(false);
    }

    // ---------------------------------------------------------------- app pinning

    private boolean isPinned() {
        ActivityManager am = getSystemService(ActivityManager.class);
        return am != null && am.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE;
    }

    /**
     * Pins the dashboard to the screen (Android "app pinning"). Without device-owner setup Android
     * always asks the user to confirm. While pinned, Home, Recents and other apps are blocked; the
     * user unpins with the system gesture (hold Back + Overview, or swipe up and hold).
     */
    private void pinDashboard() {
        if (isPinned()) return;
        // Android silently drops the "Pin this app?" prompt while the lock screen is up, and
        // the lock screen can be up underneath the dashboard (showWhenLocked). Dismiss it first:
        // a swipe lock goes away instantly; a PIN/pattern asks for it, then we pin.
        KeyguardManager km = getSystemService(KeyguardManager.class);
        if (km != null && km.isKeyguardLocked()) {
            km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override
                public void onDismissSucceeded() {
                    startPinning();
                }
            });
        } else {
            startPinning();
        }
    }

    /**
     * Opens a system screen or prompt (permission, Settings page). While pinned, Android blocks
     * every screen outside this app, so unpin first and pin again when the user comes back.
     */
    private void openSystemScreen(Runnable open) {
        if (!isPinned()) {
            open.run();
            return;
        }
        repinOnReturn = true;
        try {
            stopLockTask();
        } catch (Exception ignored) {
            // Not pinned by us after all; nothing to undo.
        }
        // Give the system a moment to leave pinning before starting the other screen.
        main.postDelayed(open, 300);
    }

    private void startPinning() {
        try {
            startLockTask();
        } catch (Exception e) {
            Toast.makeText(this, R.string.pin_failed, Toast.LENGTH_LONG).show();
        }
    }

    private boolean hasMicPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    // ---------------------------------------------------------------- voice

    /**
     * Voice listening is always on: started every time the dashboard is shown (a no-op if it is
     * already running). Starting here, in the foreground, is what Android 14+ requires for the mic.
     */
    /** Returns true if it showed a permission prompt. */
    private boolean startVoice() {
        if (!hasMicPermission()) return false;
        boolean prompted = false;
        if (!askedForNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            askedForNotifications = true;
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
            prompted = true;
        }
        VoiceCommandService.start(this);
        return prompted;
    }

    // ---------------------------------------------------------------- battery

    private boolean isIgnoringBatteryOptimizations() {
        PowerManager pm = getSystemService(PowerManager.class);
        return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
    }

    /** Asks to exempt the app from battery optimization so the system never stops listening. */
    @SuppressLint("BatteryLife") // dedicated tablet: the exemption is the point
    private void requestNoBatteryOptimization() {
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }
    }

    private boolean isDefaultHome() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RoleManager rm = getSystemService(RoleManager.class);
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                return rm.isRoleHeld(RoleManager.ROLE_HOME);
            }
        }
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo ri = getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        return ri != null && getPackageName().equals(ri.activityInfo.packageName);
    }

    private void requestHomeRole() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            RoleManager rm = getSystemService(RoleManager.class);
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                homeRoleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_HOME));
                return;
            }
        }
        startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
    }

    private void openAppSettings() {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.fromParts("package", getPackageName(), null));
        startActivity(i);
    }

    // ---------------------------------------------------------------- app drawer

    private void showDrawer(boolean show) {
        if (show && isPinned()) {
            Toast.makeText(this, R.string.pin_blocks_apps, Toast.LENGTH_SHORT).show();
            return;
        }
        drawer.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            io.execute(() -> {
                List<AppDrawerAdapter.AppEntry> apps = AppDrawerAdapter.loadApps(this);
                main.post(() -> drawerAdapter.setApps(apps));
            });
        }
    }

    /**
     * Opens an app for the "launch" voice command: brings the dashboard to the front, which then
     * opens the app from {@link #onResume}. Not an intent action, because this activity is
     * exported and other apps must not be able to unpin the dashboard this way.
     */
    static void launchFromVoice(Context context, ComponentName app) {
        voiceLaunch = app;
        voiceLaunchTime = SystemClock.elapsedRealtime();
        WakeHelper.wakeNow(context);
    }

    /** The app waiting to be opened by voice, or null. Forgets it, also if it is out of date. */
    private static ComponentName takeVoiceLaunch() {
        ComponentName app = voiceLaunch;
        voiceLaunch = null;
        return SystemClock.elapsedRealtime() - voiceLaunchTime < VOICE_LAUNCH_VALID_MS ? app : null;
    }

    private void launchApp(ComponentName app) {
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(app)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

        KeyguardManager km = getSystemService(KeyguardManager.class);
        if (km != null && km.isKeyguardLocked()) {
            // We are showing over the lock screen: ask the user to unlock first, then launch.
            km.requestDismissKeyguard(this, new KeyguardManager.KeyguardDismissCallback() {
                @Override
                public void onDismissSucceeded() {
                    startAndCloseDrawer(intent);
                }
            });
        } else {
            startAndCloseDrawer(intent);
        }
    }

    private void startAndCloseDrawer(Intent intent) {
        try {
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, R.string.launch_failed, Toast.LENGTH_SHORT).show();
        }
        showDrawer(false);
    }
}
