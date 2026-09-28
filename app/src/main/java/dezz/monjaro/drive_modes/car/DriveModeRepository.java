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

package dezz.monjaro.drive_modes.car;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import androidx.annotation.AnyThread;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;

import com.ecarx.xui.adaptapi.FunctionStatus;
import com.ecarx.xui.adaptapi.car.Car;
import com.ecarx.xui.adaptapi.car.ICar;
import com.ecarx.xui.adaptapi.car.base.ICarFunction;
import com.ecarx.xui.adaptapi.car.vehicle.IDriveMode;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntConsumer;

import dezz.monjaro.drive_modes.util.Logs;

/**
 * Single point of contact with the ECarX SDK for drive mode.
 *
 * All SDK calls happen on a dedicated "car-io" thread.
 * Listeners are notified on the UI thread.
 *
 * Only real modes leave this class: the SDK reads back
 * DRIVE_MODE_SELECTION_UNKNOWN (255) while the ECU is between two modes, and
 * that value is reported as {@link DriveModeCatalog#NO_MODE} instead. Deciding
 * which change is ours and what to request next is up to
 * {@link DriveModeSwitcher}.
 */
public final class DriveModeRepository {

    private static final int FUNC = IDriveMode.DM_FUNC_DRIVE_MODE_SELECT;
    private static final int MAX_WATCHER_RETRIES = 3;
    private static final long WATCHER_RETRY_BASE_MS = 2000L;
    private static final int MAX_INIT_RETRIES = 10;
    private static final long INIT_RETRY_DELAY_MS = 3000L;

    private static volatile DriveModeRepository INSTANCE;

    private final HandlerThread ioThread;
    private final Handler ioHandler;
    private final Handler uiHandler;
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<SupportedModesListener> supportedListeners =
            new CopyOnWriteArrayList<>();

    private volatile ICar car;
    private volatile ICarFunction carFunction;
    private volatile int[] supportedModes = new int[0];
    private volatile int lastKnownMode = DriveModeCatalog.NO_MODE;
    private volatile boolean initialized;

    private ICarFunction.IFunctionValueWatcher watcher;
    private int watcherRetries = 0;
    private int initRetries = 0;

    public interface Listener {
        /** The car reported {@code mode} — always a known mode. */
        @MainThread
        void onModeChanged(int mode);
    }

    public interface SupportedModesListener {
        @MainThread
        void onSupportedModesChanged(@NonNull int[] supportedModes);
    }

    private DriveModeRepository() {
        ioThread = new HandlerThread("car-io");
        ioThread.start();
        ioHandler = new Handler(ioThread.getLooper());
        uiHandler = new Handler(Looper.getMainLooper());
    }

    public static DriveModeRepository get() {
        DriveModeRepository local = INSTANCE;
        if (local == null) {
            synchronized (DriveModeRepository.class) {
                local = INSTANCE;
                if (local == null) {
                    INSTANCE = local = new DriveModeRepository();
                }
            }
        }
        return local;
    }

    @AnyThread
    public void init(@NonNull Context context) {
        Context appCtx = context.getApplicationContext();
        ioHandler.post(() -> initOnIo(appCtx));
    }

    @WorkerThread
    private void initOnIo(Context appCtx) {
        if (initialized) return;
        try {
            car = Car.create(appCtx);
            carFunction = car != null ? car.getICarFunction() : null;
            if (carFunction == null) {
                if (!scheduleInitRetry(appCtx, "ICarFunction == null")) return;
                return;
            }
            loadSupported();
            attemptInitialRead();
            watcher = new ICarFunction.IFunctionValueWatcher() {
                @Override
                public void onFunctionValueChanged(int functionId, int zone, int value) {
                    if (functionId != FUNC) return;
                    handleEvent(value);
                }

                @Override
                public void onCustomizeFunctionValueChanged(int functionId, int zone, float value) {}

                @Override
                public void onFunctionChanged(int functionId) {}

                @Override
                public void onSupportedFunctionStatusChanged(int functionId, int zone, FunctionStatus status) {}

                @Override
                public void onSupportedFunctionValueChanged(int functionId, int[] values) {
                    if (functionId == FUNC && values != null && values.length > 0) {
                        supportedModes = values.clone();
                        Logs.d("Supported modes updated, size=" + values.length);
                        notifySupportedChanged();
                    }
                }
            };
            registerWatcherWithRetry();
            initialized = true;
            initRetries = 0;
            Logs.d("DriveModeRepository init OK");

            // The very first getFunctionValue() right after boot sometimes
            // returns a sentinel value because the SDK isn't fully wired yet.
            // If we ended up without a known mode, retry shortly so the first
            // knob step does not have to wait for a read.
            if (lastKnownMode == DriveModeCatalog.NO_MODE) {
                ioHandler.postDelayed(() -> {
                    if (lastKnownMode == DriveModeCatalog.NO_MODE) attemptInitialRead();
                }, 1000);
            }
        } catch (Throwable t) {
            Logs.e("DriveModeRepository init failed", t);
            scheduleInitRetry(appCtx, t.getMessage());
        }
    }

    /**
     * Reads the current mode once the SDK is bound and reports it to the
     * listeners, so they know the mode before the first change arrives.
     */
    @WorkerThread
    private void attemptInitialRead() {
        int mode = readModeOnIo();
        if (mode != DriveModeCatalog.NO_MODE) {
            Logs.d("Initial mode read: " + mode);
            notifyListeners(mode);
        } else {
            Logs.w("Initial mode read gave no mode — will rely on watcher events");
        }
    }

    /** Returns true if a retry was scheduled, false if the retry budget is exhausted. */
    @WorkerThread
    private boolean scheduleInitRetry(Context appCtx, String reason) {
        if (initRetries >= MAX_INIT_RETRIES) {
            Logs.e("DriveModeRepository init giving up after "
                    + initRetries + " retries (" + reason + ")", null);
            return false;
        }
        initRetries++;
        long delay = INIT_RETRY_DELAY_MS;
        Logs.w("Init retry #" + initRetries + " in " + delay + "ms (" + reason + ")");
        ioHandler.postDelayed(() -> initOnIo(appCtx), delay);
        return true;
    }

    @WorkerThread
    private void registerWatcherWithRetry() {
        ICarFunction cf = carFunction;
        if (cf == null) return;
        try {
            cf.registerFunctionValueWatcher(FUNC, watcher);
            watcherRetries = 0;
            Logs.d("Watcher registered");
        } catch (Throwable t) {
            if (watcherRetries < MAX_WATCHER_RETRIES) {
                watcherRetries++;
                long delay = WATCHER_RETRY_BASE_MS * watcherRetries;
                Logs.w("registerFunctionValueWatcher failed: " + t.getMessage()
                        + ", retry #" + watcherRetries + " in " + delay + "ms");
                ioHandler.postDelayed(this::registerWatcherWithRetry, delay);
            } else {
                Logs.w("Watcher could not be registered after " + MAX_WATCHER_RETRIES + " attempts");
            }
        }
    }

    @WorkerThread
    private void loadSupported() {
        try {
            int[] s = carFunction.getSupportedFunctionValue(FUNC);
            if (s != null && s.length > 0) {
                supportedModes = s.clone();
                Logs.d("Supported modes: " + s.length);
                notifySupportedChanged();
                return;
            }
        } catch (Throwable t) {
            Logs.w("getSupportedFunctionValue failed: " + t.getMessage());
        }
        supportedModes = DriveModeCatalog.defaultOrder();
        Logs.d("Fallback to default set: " + supportedModes.length);
        notifySupportedChanged();
    }

    /** Watcher event, delivered on an SDK thread. The SDK only fires on changes. */
    private void handleEvent(int value) {
        if (!DriveModeCatalog.isKnownMode(value)) {
            Logs.d("Ignoring mode event " + value);
            return;
        }
        Logs.d("Mode " + lastKnownMode + " -> " + value);
        lastKnownMode = value;
        notifyListeners(value);
    }

    private void notifyListeners(int mode) {
        for (Listener l : listeners) {
            uiHandler.post(() -> {
                try {
                    l.onModeChanged(mode);
                } catch (Throwable t) {
                    Logs.w("Listener exception: " + t.getMessage(), t);
                }
            });
        }
    }

    private void notifySupportedChanged() {
        if (supportedListeners.isEmpty()) return;
        int[] snapshot = supportedModes.clone();
        for (SupportedModesListener l : supportedListeners) {
            uiHandler.post(() -> {
                try {
                    l.onSupportedModesChanged(snapshot);
                } catch (Throwable t) {
                    Logs.w("SupportedModesListener exception: " + t.getMessage(), t);
                }
            });
        }
    }

    /** Last mode the car reported, or {@link DriveModeCatalog#NO_MODE}. */
    @AnyThread
    public int getLastKnownMode() {
        return lastKnownMode;
    }

    /**
     * Reads the current mode from the SDK. Returns {@link DriveModeCatalog#NO_MODE}
     * when the SDK is not bound, the read fails, or the ECU is between modes.
     */
    @WorkerThread
    private int readModeOnIo() {
        ICarFunction cf = carFunction;
        if (cf == null) return DriveModeCatalog.NO_MODE;
        try {
            int value = cf.getFunctionValue(FUNC);
            if (!DriveModeCatalog.isKnownMode(value)) {
                Logs.d("Mode read returned " + value + " — switch in progress?");
                return DriveModeCatalog.NO_MODE;
            }
            lastKnownMode = value;
            return value;
        } catch (Throwable t) {
            Logs.w("Mode read failed: " + t.getMessage());
            return DriveModeCatalog.NO_MODE;
        }
    }

    /**
     * Reads the current mode off the UI thread and hands it (or
     * {@link DriveModeCatalog#NO_MODE}) to {@code callback} on the UI thread.
     */
    @AnyThread
    public void readCurrentModeAsync(@NonNull IntConsumer callback) {
        ioHandler.post(() -> {
            int mode = readModeOnIo();
            uiHandler.post(() -> callback.accept(mode));
        });
    }

    @NonNull
    public int[] getSupportedModes() {
        return supportedModes.clone();
    }

    public boolean isFunctionAvailable() {
        ICarFunction cf = carFunction;
        if (cf == null) return false;
        try {
            return cf.isFunctionSupported(FUNC) == FunctionStatus.active;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Asks the ECU to switch to {@code mode}. The result arrives as a watcher event. */
    @AnyThread
    public void setMode(int mode) {
        ioHandler.post(() -> setModeOnIo(mode));
    }

    @WorkerThread
    private void setModeOnIo(int mode) {
        ICarFunction cf = carFunction;
        if (cf == null) {
            Logs.w("setMode: carFunction == null");
            return;
        }
        try {
            boolean ok = cf.setFunctionValue(FUNC, mode);
            Logs.d("setFunctionValue(" + mode + ") -> " + ok);
        } catch (Throwable t) {
            Logs.w("setFunctionValue failed: " + t.getMessage());
        }
    }

    /**
     * Callback for the probe operation. All methods are invoked on the UI thread.
     */
    public interface ProbeCallback {
        /**
         * Called when probing finishes. {@code supported} lists the codes the
         * SDK did not explicitly mark as not-available. Anything else the user
         * can still add manually from the "available" chips section (e.g. SAND
         * on Monjaro — the OEM disables it but it works if forced).
         */
        @MainThread
        void onComplete(@NonNull int[] supported);

        /** Called if the SDK was not available and nothing could be probed. */
        @MainThread
        void onFailed();
    }

    /**
     * Read-only probe: asks the SDK for the supported values of the drive-mode
     * function via {@code getSupportedFunctionValue(FUNC)}. This is the same
     * call as {@link #loadSupported()} but exposed as an explicit user action
     * so the user can refresh the list and have it propagated to the settings.
     *
     * The SDK's list is generally a strict subset of physically usable modes
     * (e.g. SAND is reported as unsupported on Monjaro even though it works).
     * Anything missing the user can add manually from the "available" chips.
     */
    @AnyThread
    public void probeSupportedModes(@NonNull ProbeCallback callback) {
        ioHandler.post(() -> probeOnIo(callback));
    }

    @WorkerThread
    private void probeOnIo(ProbeCallback callback) {
        ICarFunction cf = carFunction;
        if (cf == null) {
            uiHandler.post(callback::onFailed);
            return;
        }
        int[] supported;
        try {
            supported = cf.getSupportedFunctionValue(FUNC);
        } catch (Throwable t) {
            Logs.w("probe: getSupportedFunctionValue failed: " + t.getMessage());
            uiHandler.post(callback::onFailed);
            return;
        }
        if (supported == null) supported = new int[0];
        Logs.d("Probe: SDK reports " + supported.length + " supported modes");
        if (supported.length > 0) {
            supportedModes = supported.clone();
            notifySupportedChanged();
        }
        final int[] result = supported;
        uiHandler.post(() -> callback.onComplete(result));
    }

    @AnyThread
    public void addListener(@NonNull Listener listener) {
        listeners.addIfAbsent(listener);
    }

    @AnyThread
    public void removeListener(@NonNull Listener listener) {
        listeners.remove(listener);
    }

    @AnyThread
    public void addSupportedModesListener(@NonNull SupportedModesListener listener) {
        if (supportedListeners.addIfAbsent(listener)) {
            int[] current = supportedModes.clone();
            if (current.length > 0) {
                uiHandler.post(() -> listener.onSupportedModesChanged(current));
            }
        }
    }

    @AnyThread
    public void removeSupportedModesListener(@NonNull SupportedModesListener listener) {
        supportedListeners.remove(listener);
    }

    /**
     * Tear down the SDK binding: unregister the watcher and release the Car
     * binder. After this call, {@link #init} can be invoked again to rebind.
     * Listeners are preserved (the service typically removes its own first).
     *
     * Safe to call from any thread — actual work happens on the IO thread.
     */
    @AnyThread
    public void shutdown() {
        ioHandler.post(this::shutdownOnIo);
    }

    @WorkerThread
    private void shutdownOnIo() {
        ICarFunction cf = carFunction;
        ICarFunction.IFunctionValueWatcher w = watcher;
        if (cf != null && w != null) {
            try {
                cf.unregisterFunctionValueWatcher(w);
                Logs.d("Watcher unregistered");
            } catch (Throwable t) {
                Logs.w("unregisterFunctionValueWatcher failed: " + t.getMessage());
            }
        }
        // ICar in the ECarX adaptapi has no explicit release/disconnect entry;
        // dropping our reference is the most we can do.
        watcher = null;
        carFunction = null;
        car = null;
        initialized = false;
        initRetries = 0;
        // Unwatched from here on, so the cached mode would go stale.
        lastKnownMode = DriveModeCatalog.NO_MODE;
    }
}
