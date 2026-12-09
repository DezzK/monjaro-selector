/*
 * Copyright © 2026 Dezz
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package dezz.monjaro.drive_modes.service;

import static dezz.monjaro.drive_modes.car.DriveModeCatalog.NO_MODE;

import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.view.ContextThemeWrapper;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;

import dezz.monjaro.drive_modes.MonjaroSelectorApp;
import dezz.monjaro.drive_modes.R;
import dezz.monjaro.drive_modes.car.DriveModeRepository;
import dezz.monjaro.drive_modes.car.DriveModeSwitcher;
import dezz.monjaro.drive_modes.settings.DriveModeSettings;
import dezz.monjaro.drive_modes.settings.ModeOrderEntry;
import dezz.monjaro.drive_modes.settings.PreferenceKeys;
import dezz.monjaro.drive_modes.ui.overlay.OverlayController;
import dezz.monjaro.drive_modes.util.Logs;

public class DriveModeOverlayService extends Service
        implements DriveModeRepository.Listener,
                   DriveModeRepository.SupportedModesListener,
                   SharedPreferences.OnSharedPreferenceChangeListener {

    public static final String ACTION_KNOB_STEP =
            "dezz.monjaro.drive_modes.service.KNOB_STEP";
    public static final String ACTION_SHOW_PREVIEW =
            "dezz.monjaro.drive_modes.service.SHOW_PREVIEW";
    /** Int extra of {@link #ACTION_KNOB_STEP}: knob steps to move, negative = backward. */
    public static final String EXTRA_STEP_DELTA =
            "dezz.monjaro.drive_modes.service.extra.STEP_DELTA";

    private static DriveModeOverlayService instance;

    /** Returns true while this service is alive (between onCreate and onDestroy). */
    public static boolean isRunning() {
        return instance != null;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private DriveModeRepository repository;
    private DriveModeSettings settings;
    private DriveModeSwitcher switcher;
    private OverlayController overlay;
    private int lastNightModeMask = Configuration.UI_MODE_NIGHT_UNDEFINED;
    private boolean destroyed;

    /**
     * Cached data on the UI thread. Recomputed when {@code supportedModes}
     * changes (via {@link DriveModeRepository.SupportedModesListener}) or
     * when SharedPreferences change (via
     * {@link SharedPreferences.OnSharedPreferenceChangeListener}).
     */
    private List<Integer> enabledOrderCache = Collections.emptyList();
    private Set<Integer> enabledCodesCache = Collections.emptySet();

    private final DriveModeSwitcher.Host switcherHost = new DriveModeSwitcher.Host() {
        @Override
        public void requestMode(int mode) {
            repository.setMode(mode);
        }

        @Override
        public void readMode(@NonNull IntConsumer callback) {
            readModeWhileAlive(callback);
        }

        @Override
        public void postDelayed(@NonNull Runnable task, long delayMs) {
            handler.postDelayed(task, delayMs);
        }

        @Override
        public void removeCallbacks(@NonNull Runnable task) {
            handler.removeCallbacks(task);
        }

        @Override
        public void onSwitchFailed(int actualMode) {
            handleSwitchFailed(actualMode);
        }

        @Override
        public void onSelectionApplied(int mode) {
            if (overlay != null) overlay.setSwitching(false);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        Logs.d("DriveModeOverlayService onCreate");

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NotificationHelper.NOTIFICATION_ID,
                    NotificationHelper.build(this),
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NotificationHelper.NOTIFICATION_ID,
                    NotificationHelper.build(this));
        }

        settings = MonjaroSelectorApp.get(this).getSettings();
        switcher = new DriveModeSwitcher(switcherHost, SystemClock::elapsedRealtime);
        repository = DriveModeRepository.get();
        repository.init(this);
        repository.addListener(this);
        repository.addSupportedModesListener(this);
        switcher.onModeObserved(repository.getLastKnownMode());

        overlay = createOverlayForCurrentTheme();
        lastNightModeMask = getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK;

        recomputeEnabledCache(repository.getSupportedModes());

        settings.getPrefs().registerOnSharedPreferenceChangeListener(this);
    }

    private OverlayController createOverlayForCurrentTheme() {
        ContextThemeWrapper themed = new ContextThemeWrapper(
                this, R.style.Theme_MonjaroDriveModes);
        OverlayController c = new OverlayController(themed);
        c.setOnModeTapListener(this::handleModeTap);
        c.setCarouselMode(settings.isCarouselMode());
        return c;
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        int newNight = newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK;
        if (newNight != lastNightModeMask) {
            Logs.d("UI mode changed (night=" + newNight + ") — recreating overlay");
            lastNightModeMask = newNight;
            if (overlay != null) overlay.dispose();
            overlay = createOverlayForCurrentTheme();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            switch (intent.getAction()) {
                case ACTION_KNOB_STEP:
                    handleKnobStep(intent.getIntExtra(EXTRA_STEP_DELTA, 0));
                    break;
                case ACTION_SHOW_PREVIEW:
                    handleShowPreview();
                    break;
            }
        }
        return START_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        Logs.d("DriveModeOverlayService onDestroy");
        instance = null;
        destroyed = true;
        if (settings != null) {
            settings.getPrefs().unregisterOnSharedPreferenceChangeListener(this);
        }
        if (switcher != null) {
            switcher.cancel();
        }
        handler.removeCallbacksAndMessages(null);
        if (repository != null) {
            repository.removeListener(this);
            repository.removeSupportedModesListener(this);
            // The SDK binding lives in a singleton: clean up watcher + Car
            // references so a future service restart starts from a clean slate.
            repository.shutdown();
        }
        if (overlay != null) {
            overlay.dispose();
        }
        super.onDestroy();
    }

    @MainThread
    @Override
    public void onModeChanged(int mode) {
        if (destroyed) return;
        if (switcher.onModeObserved(mode) != DriveModeSwitcher.Observation.EXTERNAL) return;
        // Someone else (voice, another app) switched the mode: show it. Modes
        // outside the user's list are ignored — those are usually background
        // ECU changes on ignition off / app start that nobody asked to see.
        if (!enabledCodesCache.contains(mode)) return;
        showOverlay(mode, settings.getAutoHideSwitchMs());
    }

    @MainThread
    @Override
    public void onSupportedModesChanged(@NonNull int[] supportedModes) {
        Logs.d("Supported modes updated, size=" + supportedModes.length);
        recomputeEnabledCache(supportedModes);
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, @Nullable String key) {
        if (PreferenceKeys.KEY_MODE_ORDER.equals(key) || key == null) {
            recomputeEnabledCache(repository.getSupportedModes());
        }
        if (PreferenceKeys.KEY_CAROUSEL_MODE.equals(key) || key == null) {
            if (overlay != null) overlay.setCarouselMode(settings.isCarouselMode());
        }
        // KEY_AUTO_HIDE_* are read directly at show time — no extra handling needed.
    }

    /**
     * Rebuilds enabledOrder/enabledCodes cache from current settings and the
     * provided supported list. Also persists the merged list if supported has
     * changed relative to the saved order.
     */
    @MainThread
    private void recomputeEnabledCache(@NonNull int[] supportedModes) {
        List<ModeOrderEntry> order = settings.mergeWithSupported(supportedModes);
        List<Integer> newOrder = new ArrayList<>();
        Set<Integer> newCodes = new HashSet<>();
        for (ModeOrderEntry e : order) {
            if (e.enabled) {
                newOrder.add(e.code);
                newCodes.add(e.code);
            }
        }
        enabledOrderCache = Collections.unmodifiableList(newOrder);
        enabledCodesCache = Collections.unmodifiableSet(newCodes);
    }

    /**
     * Handles a knob step from {@link dezz.monjaro.drive_modes.knob.KnobReceiver}.
     *
     * The step starts from the switcher's selection, not from a fresh read of
     * the car: right after a click the ECU is still switching and reads back
     * no mode (or the old one). For 2/3-click series the car is sent straight
     * to the final mode while the overlay animates through the ones between.
     */
    @MainThread
    private void handleKnobStep(int delta) {
        Logs.d("Knob step: delta=" + delta);
        List<Integer> order = enabledOrderCache;
        if (delta == 0 || order.isEmpty()) return;
        int current = switcher.getSelectedMode();
        if (current == NO_MODE) {
            // Nothing heard from the car yet (e.g. right after boot): read it
            // once and retry. Guessing would yank the car to the first mode.
            readModeWhileAlive(mode -> {
                if (mode == NO_MODE) {
                    Logs.w("Knob step ignored — current mode not known");
                    return;
                }
                switcher.onModeObserved(mode);
                handleKnobStep(delta);
            });
            return;
        }
        int switchMs = settings.getAutoHideSwitchMs();

        // "Wake on first press": while the overlay is hidden the knob only
        // reveals it at the current mode (no switch), mimicking the stock
        // selector. Events received while it is visible switch modes.
        if (settings.isWakeFirstOnKnob() && !overlay.isShowing()) {
            Logs.d("Knob step: wake-on-first-press — showing current mode");
            showOverlay(current, switchMs);
            return;
        }
        if (order.size() < 2) {
            Logs.d("Knob step: nothing to switch between (enabled<2)");
            showOverlay(current, switchMs);
            return;
        }

        List<Integer> path = DriveModeSwitcher.stepPath(current, delta, order);
        int target = path.get(path.size() - 1);
        switcher.select(target);
        if (path.size() == 1) {
            showOverlay(target, switchMs);
        } else {
            overlay.animateStepsTo(order, current, path, switcher.isSwitching(), switchMs);
        }
    }

    @MainThread
    private void handleShowPreview() {
        if (enabledOrderCache.isEmpty()) {
            Logs.d("Preview: no enabled modes");
            return;
        }
        int previewMs = settings.getAutoHidePreviewMs();
        if (switcher.getSelectedMode() != NO_MODE) {
            showOverlay(switcher.getSelectedMode(), previewMs);
            return;
        }
        readModeWhileAlive(mode -> {
            switcher.onModeObserved(mode);
            showOverlay(switcher.getSelectedMode(), previewMs);
        });
    }

    /** Handles a tap on an overlay tile — switch to that mode. */
    @MainThread
    private void handleModeTap(int modeCode) {
        Logs.d("Tile tap: " + modeCode);
        if (!enabledCodesCache.contains(modeCode)) return;
        switcher.select(modeCode);
        showOverlay(modeCode, settings.getAutoHideTapMs());
    }

    /** The car refused the selection: show the mode it really stays in. */
    @MainThread
    private void handleSwitchFailed(int actualMode) {
        if (enabledCodesCache.contains(actualMode)) {
            showOverlay(actualMode, settings.getAutoHideSwitchMs());
        } else if (overlay.isShowing()) {
            overlay.hide();
        }
    }

    /** Reads the car's mode; drops the answer if the service is gone by then. */
    /** Shows the enabled modes with {@code code} selected, and whether the car is still switching. */
    @MainThread
    private void showOverlay(int code, int autoHideMs) {
        overlay.show(enabledOrderCache, code, switcher.isSwitching(), autoHideMs);
    }

    private void readModeWhileAlive(@NonNull IntConsumer callback) {
        repository.readCurrentModeAsync(mode -> {
            if (!destroyed) callback.accept(mode);
        });
    }
}
