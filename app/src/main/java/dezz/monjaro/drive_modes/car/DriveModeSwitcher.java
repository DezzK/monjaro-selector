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

import static dezz.monjaro.drive_modes.car.DriveModeCatalog.NO_MODE;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;

import dezz.monjaro.drive_modes.util.Logs;

/**
 * Moves the car to the drive mode the user selects with the knob or a tile tap.
 *
 * The ECU applies a mode asynchronously: while a switch is in progress the SDK
 * reads back DRIVE_MODE_SELECTION_UNKNOWN, and a request sent during that
 * window may be dropped. So the next knob position is never derived from a
 * fresh read of the car. Instead the selection is kept here and the car is
 * driven one request at a time:
 *  - Every click moves the selection from the pending target (or from the
 *    car's mode when idle), so fast clicks never lose or repeat a step.
 *  - Only one request is in flight. Clicks made meanwhile just move the
 *    target, which is sent as soon as the car confirms the current request.
 *  - A request the car has not confirmed in time is checked with an explicit
 *    read and resent; if the car keeps refusing it, the selection falls back
 *    to the mode the car actually has and the host is told.
 *  - Once the car has the selected mode, the host is told too, so the UI can
 *    stop showing that it is switching.
 *
 * No Android dependencies: car I/O and timers go through {@link Host}.
 */
@MainThread
public final class DriveModeSwitcher {

    /** Time the car gets to confirm a request before its mode is read back. */
    static final long VERIFY_DELAY_MS = 1500L;
    /** Re-read interval while the car reports that it is between modes. */
    static final long TRANSITION_RECHECK_MS = 500L;
    /** Longest the car may stay between modes after a request. */
    static final long MAX_TRANSITION_MS = 8000L;
    /** Sends of one target before accepting that the car refuses it. */
    static final int MAX_ATTEMPTS = 3;

    /** How {@link #onModeObserved} classified a mode reported by the car. */
    public enum Observation {
        /** Same mode as already known. */
        UNCHANGED,
        /** First mode learned — a sync, not a change. */
        INITIAL,
        /** Reported while our own request is in flight. */
        OWN,
        /** Switched by someone else: voice, another app, the stock selector. */
        EXTERNAL
    }

    public interface Host {
        /** Asks the car to switch to {@code mode}; the outcome comes back via {@link #onModeObserved}. */
        void requestMode(int mode);

        /** Reads the car's mode and delivers it, or {@code NO_MODE}, to {@code callback} on the main thread. */
        void readMode(@NonNull IntConsumer callback);

        void postDelayed(@NonNull Runnable task, long delayMs);

        void removeCallbacks(@NonNull Runnable task);

        /** The car refused the selection and stays in {@code actualMode}. */
        void onSwitchFailed(int actualMode);

        /** The car has the selected {@code mode}: the switch the user asked for is done. */
        void onSelectionApplied(int mode);
    }

    private final Host host;
    private final LongSupplier clock;
    private final Runnable verifyTask = this::verify;

    /** Last mode reported by the car. */
    private int actual = NO_MODE;
    /** Mode the user selected that the car has not confirmed yet. */
    private int target = NO_MODE;
    /** Mode of the request the car is processing; set whenever {@link #target} is. */
    private int inFlight = NO_MODE;
    private int attempts;
    private long sentAt;
    /** Bumped on every send so the read-back of an older request is ignored. */
    private int generation;

    public DriveModeSwitcher(@NonNull Host host, @NonNull LongSupplier clock) {
        this.host = host;
        this.clock = clock;
    }

    /**
     * Where the selection points: the pending target, or the car's mode when
     * idle. {@code NO_MODE} if neither is known yet.
     */
    public int getSelectedMode() {
        return target != NO_MODE ? target : actual;
    }

    /** True while the car has not reached the selected mode yet. */
    public boolean isSwitching() {
        return target != NO_MODE;
    }

    /** Selects {@code mode}: requests it now, or once the request in flight settles. */
    public void select(int mode) {
        target = mode;
        if (inFlight != NO_MODE) return;
        if (mode == actual) {
            target = NO_MODE;
            return;
        }
        send(mode);
    }

    /** Takes a mode reported by the car, from the watcher or a read. */
    @NonNull
    public Observation onModeObserved(int mode) {
        if (mode == NO_MODE) return Observation.UNCHANGED;
        int previous = actual;
        actual = mode;
        if (inFlight != NO_MODE) {
            if (mode == inFlight) settle();
            return Observation.OWN;
        }
        if (mode == previous) return Observation.UNCHANGED;
        return previous == NO_MODE ? Observation.INITIAL : Observation.EXTERNAL;
    }

    /** Drops the pending selection; late results of earlier requests are ignored. */
    public void cancel() {
        generation++;
        finish();
    }

    private void send(int mode) {
        attempts = mode == inFlight ? attempts + 1 : 1;
        inFlight = mode;
        sentAt = clock.getAsLong();
        generation++;
        Logs.d("Requesting mode " + mode + " (attempt " + attempts + ")");
        host.requestMode(mode);
        host.removeCallbacks(verifyTask);
        host.postDelayed(verifyTask, VERIFY_DELAY_MS);
    }

    /** The car reached the mode in flight: go on to a newer target, if any. */
    private void settle() {
        host.removeCallbacks(verifyTask);
        inFlight = NO_MODE;
        if (target == actual) {
            applied();
        } else {
            send(target);
        }
    }

    private void verify() {
        if (inFlight == NO_MODE) return;
        int gen = generation;
        host.readMode(mode -> onVerifyRead(gen, mode));
    }

    private void onVerifyRead(int gen, int mode) {
        if (gen != generation || inFlight == NO_MODE) return;
        if (mode == NO_MODE) {
            // Still between modes (or no answer): look again a bit later.
            if (clock.getAsLong() - sentAt < MAX_TRANSITION_MS) {
                host.postDelayed(verifyTask, TRANSITION_RECHECK_MS);
            } else {
                giveUp();
            }
            return;
        }
        onModeObserved(mode);
        if (gen != generation || inFlight == NO_MODE) return; // Settled by this read.
        if (target == actual) {
            // The user came back to the mode the car kept.
            applied();
        } else if (attempts < MAX_ATTEMPTS) {
            Logs.w("Car stays in " + actual + " instead of " + inFlight + " — resending");
            send(target);
        } else {
            giveUp();
        }
    }

    private void giveUp() {
        Logs.w("Car refused mode " + target + ", stays in " + actual);
        finish();
        host.onSwitchFailed(actual);
    }

    /** The car has the selection: done, and the host is told. */
    private void applied() {
        int mode = target;
        finish();
        host.onSelectionApplied(mode);
    }

    private void finish() {
        host.removeCallbacks(verifyTask);
        inFlight = NO_MODE;
        target = NO_MODE;
    }

    /**
     * Modes visited by {@code delta} knob steps from {@code from} over
     * {@code order}, wrapping around; the last one is the destination and a
     * negative delta walks backward. A {@code from} outside the list counts as
     * the slot before the first mode (forward) or after the last (backward).
     */
    @NonNull
    public static List<Integer> stepPath(int from, int delta, @NonNull List<Integer> order) {
        int n = order.size();
        int steps = Math.abs(delta);
        List<Integer> path = new ArrayList<>(steps);
        if (n == 0) return path;
        int sign = Integer.signum(delta);
        int index = order.indexOf(from);
        if (index < 0) index = sign > 0 ? -1 : n;
        for (int k = 0; k < steps; k++) {
            index = Math.floorMod(index + sign, n);
            path.add(order.get(index));
        }
        return path;
    }
}
