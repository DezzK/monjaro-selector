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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import static dezz.monjaro.drive_modes.car.DriveModeCatalog.NO_MODE;

import androidx.annotation.NonNull;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.IntConsumer;

import dezz.monjaro.drive_modes.car.DriveModeSwitcher.Observation;

public class DriveModeSwitcherTest {

    private static final int ECO = 1;
    private static final int SPORT = 2;
    private static final int ADAPTIVE = 3;
    private static final int OFFROAD = 4;
    private static final int COMFORT = 5;
    private static final List<Integer> ORDER = Arrays.asList(ECO, SPORT, ADAPTIVE, OFFROAD);

    private FakeHost host;
    private DriveModeSwitcher switcher;

    @Before
    public void setUp() {
        host = new FakeHost();
        switcher = new DriveModeSwitcher(host, () -> host.now);
    }

    @Test
    public void stepPathWalksForwardAndWraps() {
        assertEquals(List.of(SPORT), DriveModeSwitcher.stepPath(ECO, 1, ORDER));
        assertEquals(List.of(ECO), DriveModeSwitcher.stepPath(OFFROAD, 1, ORDER));
        assertEquals(List.of(ADAPTIVE, OFFROAD, ECO), DriveModeSwitcher.stepPath(SPORT, 3, ORDER));
    }

    @Test
    public void stepPathWalksBackwardAndWraps() {
        assertEquals(List.of(OFFROAD), DriveModeSwitcher.stepPath(ECO, -1, ORDER));
        assertEquals(List.of(SPORT, ECO), DriveModeSwitcher.stepPath(ADAPTIVE, -2, ORDER));
    }

    @Test
    public void stepPathFromModeOutsideListStartsAtEdge() {
        assertEquals(List.of(ECO), DriveModeSwitcher.stepPath(COMFORT, 1, ORDER));
        assertEquals(List.of(OFFROAD), DriveModeSwitcher.stepPath(COMFORT, -1, ORDER));
        assertEquals(List.of(ECO, SPORT), DriveModeSwitcher.stepPath(NO_MODE, 2, ORDER));
    }

    @Test
    public void stepPathOverEmptyListIsEmpty() {
        assertTrue(DriveModeSwitcher.stepPath(ECO, 1, Collections.emptyList()).isEmpty());
    }

    @Test
    public void observationsAreClassified() {
        assertEquals(Observation.INITIAL, switcher.onModeObserved(ECO));
        assertEquals(Observation.UNCHANGED, switcher.onModeObserved(ECO));
        assertEquals(Observation.EXTERNAL, switcher.onModeObserved(SPORT));
        assertEquals(Observation.UNCHANGED, switcher.onModeObserved(NO_MODE));
        assertEquals(SPORT, switcher.getSelectedMode());
    }

    /**
     * The reported bug: Eco → Sport → back to Eco → Adaptive. Clicks come
     * while the car is still switching, when reading it back gives no mode.
     */
    @Test
    public void clicksDuringSwitchStepFromSelectionNotFromCar() {
        switcher.onModeObserved(ECO);

        click(1);
        assertEquals(SPORT, switcher.getSelectedMode());
        assertEquals(List.of(SPORT), host.requests);

        click(1);
        assertEquals(ADAPTIVE, switcher.getSelectedMode());
        assertEquals("one request at a time", List.of(SPORT), host.requests);

        assertEquals(Observation.OWN, switcher.onModeObserved(SPORT));
        assertEquals(List.of(SPORT, ADAPTIVE), host.requests);

        click(1);
        assertEquals(OFFROAD, switcher.getSelectedMode());
        assertEquals(Observation.OWN, switcher.onModeObserved(ADAPTIVE));
        assertEquals(Observation.OWN, switcher.onModeObserved(OFFROAD));

        assertEquals(List.of(SPORT, ADAPTIVE, OFFROAD), host.requests);
        assertEquals(OFFROAD, switcher.getSelectedMode());
        assertTrue(host.idle());
        assertTrue(host.failures.isEmpty());
        assertEquals(Observation.EXTERNAL, switcher.onModeObserved(ECO));
    }

    @Test
    public void selectingCurrentModeSendsNothing() {
        switcher.onModeObserved(SPORT);
        switcher.select(SPORT);
        assertTrue(host.requests.isEmpty());
        assertTrue(host.idle());
    }

    @Test
    public void droppedRequestIsResent() {
        switcher.onModeObserved(ECO);
        switcher.select(SPORT);

        host.advance(DriveModeSwitcher.VERIFY_DELAY_MS);
        host.answerRead(ECO);
        assertEquals(List.of(SPORT, SPORT), host.requests);

        assertEquals(Observation.OWN, switcher.onModeObserved(SPORT));
        assertEquals(SPORT, switcher.getSelectedMode());
        assertTrue(host.idle());
        assertTrue(host.failures.isEmpty());
    }

    @Test
    public void readBackConfirmsWithoutWatcherEvent() {
        switcher.onModeObserved(ECO);
        switcher.select(SPORT);

        host.advance(DriveModeSwitcher.VERIFY_DELAY_MS);
        host.answerRead(SPORT);

        assertEquals(List.of(SPORT), host.requests);
        assertEquals(SPORT, switcher.getSelectedMode());
        assertTrue(host.idle());
    }

    @Test
    public void refusedModeFallsBackToCarMode() {
        switcher.onModeObserved(ECO);
        switcher.select(OFFROAD);

        for (int i = 0; i < DriveModeSwitcher.MAX_ATTEMPTS; i++) {
            host.advance(DriveModeSwitcher.VERIFY_DELAY_MS);
            host.answerRead(ECO);
        }

        assertEquals(List.of(OFFROAD, OFFROAD, OFFROAD), host.requests);
        assertEquals(List.of(ECO), host.failures);
        assertEquals(ECO, switcher.getSelectedMode());
        assertTrue(host.idle());
    }

    @Test
    public void switchInProgressIsAwaitedWithoutResending() {
        switcher.onModeObserved(ECO);
        switcher.select(SPORT);

        host.advance(DriveModeSwitcher.VERIFY_DELAY_MS);
        host.answerRead(NO_MODE);
        host.advance(DriveModeSwitcher.TRANSITION_RECHECK_MS);
        host.answerRead(NO_MODE);
        assertEquals(Observation.OWN, switcher.onModeObserved(SPORT));

        assertEquals(List.of(SPORT), host.requests);
        assertTrue(host.idle());
        assertTrue(host.failures.isEmpty());
    }

    @Test
    public void endlessSwitchGivesUp() {
        switcher.onModeObserved(ECO);
        switcher.select(SPORT);

        host.advance(DriveModeSwitcher.VERIFY_DELAY_MS);
        for (int i = 0; i < 100 && host.failures.isEmpty(); i++) {
            host.answerRead(NO_MODE);
            host.advance(DriveModeSwitcher.TRANSITION_RECHECK_MS);
        }

        assertEquals(List.of(ECO), host.failures);
        assertEquals(List.of(SPORT), host.requests);
        assertTrue(host.now >= DriveModeSwitcher.MAX_TRANSITION_MS);
        assertTrue(host.idle());
    }

    @Test
    public void goingBackDuringSwitchReturnsCarToStart() {
        switcher.onModeObserved(ECO);
        click(1);
        click(-1);
        assertEquals(ECO, switcher.getSelectedMode());
        assertEquals(List.of(SPORT), host.requests);

        switcher.onModeObserved(SPORT);
        assertEquals(List.of(SPORT, ECO), host.requests);
        switcher.onModeObserved(ECO);

        assertEquals(ECO, switcher.getSelectedMode());
        assertTrue(host.idle());
    }

    @Test
    public void goingBackAfterDroppedRequestStopsThere() {
        switcher.onModeObserved(ECO);
        click(1);
        click(-1);

        host.advance(DriveModeSwitcher.VERIFY_DELAY_MS);
        host.answerRead(ECO);

        assertEquals(List.of(SPORT), host.requests);
        assertEquals(ECO, switcher.getSelectedMode());
        assertTrue(host.idle());
        assertTrue(host.failures.isEmpty());
    }

    @Test
    public void staleReadBackIsIgnored() {
        switcher.onModeObserved(ECO);
        switcher.select(SPORT);

        host.advance(DriveModeSwitcher.VERIFY_DELAY_MS);
        switcher.onModeObserved(SPORT);
        host.answerRead(ECO);

        assertEquals(List.of(SPORT), host.requests);
        assertEquals(SPORT, switcher.getSelectedMode());
        assertTrue(host.failures.isEmpty());
    }

    @Test
    public void otherModeDuringRequestIsNotExternal() {
        switcher.onModeObserved(ECO);
        switcher.select(SPORT);

        assertEquals(Observation.OWN, switcher.onModeObserved(COMFORT));
        assertEquals(SPORT, switcher.getSelectedMode());
        assertEquals(List.of(SPORT), host.requests);
    }

    @Test
    public void cancelDropsPendingSelection() {
        switcher.onModeObserved(ECO);
        switcher.select(SPORT);

        host.advance(DriveModeSwitcher.VERIFY_DELAY_MS);
        switcher.cancel();
        host.answerRead(ECO);
        host.advance(DriveModeSwitcher.MAX_TRANSITION_MS);

        assertEquals(List.of(SPORT), host.requests);
        assertEquals(ECO, switcher.getSelectedMode());
        assertTrue(host.idle());
        assertTrue(host.failures.isEmpty());
    }

    @Test
    public void switchingLastsUntilCarHasSelection() {
        switcher.onModeObserved(ECO);
        assertFalse(switcher.isSwitching());

        switcher.select(SPORT);
        assertTrue(switcher.isSwitching());
        assertTrue(host.applied.isEmpty());

        switcher.onModeObserved(SPORT);
        assertFalse(switcher.isSwitching());
        assertEquals(List.of(SPORT), host.applied);
    }

    @Test
    public void intermediateModeDoesNotEndSwitching() {
        switcher.onModeObserved(ECO);
        click(1);
        click(1);

        switcher.onModeObserved(SPORT);
        assertTrue("car is on its way to the newer selection", switcher.isSwitching());
        assertTrue(host.applied.isEmpty());

        switcher.onModeObserved(ADAPTIVE);
        assertFalse(switcher.isSwitching());
        assertEquals(List.of(ADAPTIVE), host.applied);
    }

    @Test
    public void readBackOfSelectionEndsSwitching() {
        switcher.onModeObserved(ECO);
        switcher.select(SPORT);

        host.advance(DriveModeSwitcher.VERIFY_DELAY_MS);
        host.answerRead(SPORT);

        assertFalse(switcher.isSwitching());
        assertEquals(List.of(SPORT), host.applied);
    }

    @Test
    public void comingBackToKeptModeEndsSwitching() {
        switcher.onModeObserved(ECO);
        click(1);
        click(-1);

        host.advance(DriveModeSwitcher.VERIFY_DELAY_MS);
        host.answerRead(ECO);

        assertFalse(switcher.isSwitching());
        assertEquals(List.of(ECO), host.applied);
    }

    @Test
    public void refusedModeIsNotApplied() {
        switcher.onModeObserved(ECO);
        switcher.select(OFFROAD);

        for (int i = 0; i < DriveModeSwitcher.MAX_ATTEMPTS; i++) {
            host.advance(DriveModeSwitcher.VERIFY_DELAY_MS);
            host.answerRead(ECO);
        }

        assertFalse(switcher.isSwitching());
        assertTrue(host.applied.isEmpty());
        assertEquals(List.of(ECO), host.failures);
    }

    /** What the service does for a knob click. */
    private void click(int delta) {
        List<Integer> path = DriveModeSwitcher.stepPath(switcher.getSelectedMode(), delta, ORDER);
        switcher.select(path.get(path.size() - 1));
    }

    private static final class FakeHost implements DriveModeSwitcher.Host {

        long now;
        final List<Integer> requests = new ArrayList<>();
        final List<Integer> failures = new ArrayList<>();
        final List<Integer> applied = new ArrayList<>();
        private final List<IntConsumer> pendingReads = new ArrayList<>();
        private final List<Scheduled> scheduled = new ArrayList<>();

        private static final class Scheduled {
            final long at;
            final Runnable task;

            Scheduled(long at, Runnable task) {
                this.at = at;
                this.task = task;
            }
        }

        @Override
        public void requestMode(int mode) {
            requests.add(mode);
        }

        @Override
        public void readMode(@NonNull IntConsumer callback) {
            pendingReads.add(callback);
        }

        @Override
        public void postDelayed(@NonNull Runnable task, long delayMs) {
            scheduled.add(new Scheduled(now + delayMs, task));
        }

        @Override
        public void removeCallbacks(@NonNull Runnable task) {
            scheduled.removeIf(s -> s.task == task);
        }

        @Override
        public void onSwitchFailed(int actualMode) {
            failures.add(actualMode);
        }

        @Override
        public void onSelectionApplied(int mode) {
            applied.add(mode);
        }

        /** Moves the clock forward, running the tasks that fall due on the way. */
        void advance(long ms) {
            long end = now + ms;
            while (true) {
                Scheduled next = null;
                for (Scheduled s : scheduled) {
                    if (s.at <= end && (next == null || s.at < next.at)) next = s;
                }
                if (next == null) break;
                scheduled.remove(next);
                now = next.at;
                next.task.run();
            }
            now = end;
        }

        /** Answers the oldest pending read of the car's mode. */
        void answerRead(int mode) {
            assertFalse("no read pending", pendingReads.isEmpty());
            pendingReads.remove(0).accept(mode);
        }

        boolean idle() {
            return scheduled.isEmpty() && pendingReads.isEmpty();
        }
    }
}
