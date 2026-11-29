package com.sap.sailing.domain.test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mockito.ArgumentCaptor;

import com.sap.sailing.domain.base.Competitor;
import com.sap.sailing.domain.base.CompetitorWithBoat;
import com.sap.sailing.domain.base.impl.CompetitorWithBoatImpl;
import com.sap.sailing.domain.base.impl.DynamicBoat;
import com.sap.sailing.domain.common.TrackedRaceStatusEnum;
import com.sap.sailing.domain.common.tracking.GPSFixMoving;
import com.sap.sailing.domain.common.tracking.impl.GPSFixMovingImpl;
import com.sap.sailing.domain.tracking.DynamicGPSFixTrack;
import com.sap.sailing.domain.tracking.GPSFixTrack;
import com.sap.sailing.domain.tracking.impl.CourseChangeBasedTrackApproximation;
import com.sap.sailing.domain.tracking.impl.DynamicTrackedRaceImpl;
import com.sap.sailing.domain.tracking.impl.TrackedRaceImpl;
import com.sap.sailing.domain.tracking.impl.TrackedRaceStatusImpl;
import com.sap.sse.common.TimePoint;
import com.sap.sse.common.Util;
import com.sap.sse.common.impl.DegreeBearingImpl;
import com.sap.sse.common.impl.DegreePosition;
import com.sap.sse.common.impl.KnotSpeedWithBearingImpl;

/**
 * Exercises the lifecycle locking around {@link TrackedRaceImpl#approximate(Competitor, TimePoint, TimePoint)}.
 * Latches pause one competitor's track-fix analysis inside a query or constructor, allowing the tests to check that
 * another competitor can query its existing analysis state while suspension waits for the paused operation to finish.
 * The competitors deliberately share a hash code so these checks also cover contention inside the approximator map,
 * independently of JVM-specific identity hash codes and ConcurrentHashMap bucket-head optimizations.
 */
@Timeout(30)
public class TrackedRaceApproximatorConcurrencyTest {
    private final TimePoint start = TimePoint.of(/* millis */ 1000000);
    private final TimePoint end = start.plus(/* milliseconds */ 600000);
    private final CompetitorWithBoat first = new SameHashCompetitor("Blocked competitor");
    private final CompetitorWithBoat second = new SameHashCompetitor("Independent competitor");
    private final CompetitorWithBoat bucketHead = new SameHashCompetitor("Hash bucket head");
    private final ExecutorService executor = Executors.newFixedThreadPool(/* nThreads */ 2);
    private DynamicTrackedRaceImpl race;

    @BeforeEach
    public void setUp() throws Exception {
        race = TrackBasedTest.createTestTrackedRace("Regatta", "Race", "505",
                TrackBasedTest.createCompetitorAndBoatsMap(first, second, bucketHead), start,
                /* useMarkPassingCalculator */ false);
        for (int minute = 0; minute < 6; minute++) {
            addFix(first, minute);
            addFix(second, minute);
            addFix(bucketHead, minute);
        }
        race.setStatus(new TrackedRaceStatusImpl(TrackedRaceStatusEnum.TRACKING, /* loadingProgress */ 1));
        // Drain background maneuver work before installing the controlled blocking points.
        race.getManeuvers(first, /* waitForLatest */ true);
        race.getManeuvers(second, /* waitForLatest */ true);
        race.getManeuvers(bucketHead, /* waitForLatest */ true);
        // All three competitors deliberately share a hash code. Put an unrelated entry first in their bucket so
        // computeIfAbsent cannot use the bucket-head shortcut available on newer JDKs. On Java 8 even a hit at
        // the bucket head takes the bucket monitor; warming the second approximator alone does not avoid that lock.
        final Map<Competitor, CourseChangeBasedTrackApproximation> approximators = approximators();
        approximators.values().forEach(CourseChangeBasedTrackApproximation::detachFromTrack);
        approximators.clear();
        race.approximate(bucketHead, start, end);
        race.approximate(second, start, end);
    }

    @AfterEach
    public void tearDown() throws InterruptedException {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(/* timeout */ 5, TimeUnit.SECONDS), "Workers must finish after releasing latches");
    }

    @Test
    public void blockedQueryDoesNotBlockAnotherCompetitor() throws Exception {
        final BlockedOperation blocked = new BlockedOperation();
        blockQuery(blocked);
        assertOtherCompetitorCanApproximate(blocked);
    }

    @Test
    public void blockedConstructionDoesNotBlockAnotherCompetitor() throws Exception {
        final BlockedOperation blocked = new BlockedOperation();
        blockConstruction(blocked);
        assertOtherCompetitorCanApproximate(blocked);
    }

    @Test
    public void suspensionWaitsForConstructionAndRetiresItsListener() throws Exception {
        final BlockedOperation blocked = new BlockedOperation();
        final GPSFixTrack<Competitor, GPSFixMoving> track = blockConstruction(blocked);
        final Future<?> construction = executor.submit(() -> race.approximate(first, start, end));
        try {
            blocked.awaitEntered();
            // The constructor has registered its listener, but computeIfAbsent has not published it yet.
            final ArgumentCaptor<CourseChangeBasedTrackApproximation> created =
                    ArgumentCaptor.forClass(CourseChangeBasedTrackApproximation.class);
            verify(track).addListener(created.capture());
            assertNull(approximators().get(first));
            assertSuspensionWaits(blocked, race::suspendAllCachesNotUpdatingWhileLoading);
            construction.get(/* timeout */ 5, TimeUnit.SECONDS);
            verify(track).removeListener(created.getValue());
            final int processed = created.getValue().getNumberOfFixesAdded();
            addFix(first, /* minute */ 7);
            assertEquals(processed, created.getValue().getNumberOfFixesAdded(),
                    "A constructor overlapping suspension must not leave an active listener behind");
            assertTrue(approximators().isEmpty());
            assertTrue(Util.isEmpty(race.approximate(first, start, end)));
            assertTrue(approximators().isEmpty(), "Requests during suspension must not recreate an approximator");
            race.resumeAllCachesNotUpdatingWhileLoading();
            race.approximate(first, start, end);
            assertNotNull(approximators().get(first));
        } finally {
            blocked.release();
        }
    }

    @Test
    public void loadingWaitsForInFlightQueryBeforeRetiringApproximators() throws Exception {
        final BlockedOperation blocked = new BlockedOperation();
        blockQuery(blocked);
        final Future<?> query = executor.submit(() -> race.approximate(first, start, end));
        try {
            blocked.awaitEntered();
            assertSuspensionWaits(blocked, () -> race.setStatus(
                    new TrackedRaceStatusImpl(TrackedRaceStatusEnum.LOADING, /* loadingProgress */ 0)));
            query.get(/* timeout */ 5, TimeUnit.SECONDS);
            assertTrue(approximators().isEmpty());
            assertTrue(Util.isEmpty(race.approximate(first, start, end)));
            race.setStatus(new TrackedRaceStatusImpl(TrackedRaceStatusEnum.TRACKING, /* loadingProgress */ 1));
            race.approximate(first, start, end);
            assertNotNull(approximators().get(first));
        } finally {
            blocked.release();
        }
    }

    private void assertOtherCompetitorCanApproximate(final BlockedOperation blocked) throws Exception {
        final Future<?> firstRequest = executor.submit(() -> race.approximate(first, start, end));
        try {
            blocked.awaitEntered();
            final Future<?> secondRequest = executor.submit(() -> race.approximate(second, start, end));
            assertDoesNotThrow(() -> secondRequest.get(/* timeout */ 5, TimeUnit.SECONDS),
                    "Another competitor must finish while the first competitor remains blocked");
        } finally {
            blocked.release();
        }
        firstRequest.get(/* timeout */ 5, TimeUnit.SECONDS);
    }

    private void assertSuspensionWaits(final BlockedOperation blocked, final Runnable suspend) throws Exception {
        final CountDownLatch suspensionStarted = new CountDownLatch(/* count */ 1);
        final Future<?> suspension = executor.submit(() -> {
            suspensionStarted.countDown();
            suspend.run();
        });
        assertTrue(suspensionStarted.await(/* timeout */ 5, TimeUnit.SECONDS));
        assertThrows(TimeoutException.class, () -> suspension.get(/* timeout */ 200, TimeUnit.MILLISECONDS),
                "Suspension must wait for the in-flight approximation before retiring its state");
        blocked.release();
        suspension.get(/* timeout */ 5, TimeUnit.SECONDS);
    }

    private void blockQuery(final BlockedOperation blocked) throws Exception {
        race.approximate(first, start, end);
        final CourseChangeBasedTrackApproximation original = approximators().get(first);
        final CourseChangeBasedTrackApproximation approximation = spy(original);
        // Move the listener registration to the spy so retirement still exercises the actual listener lifecycle.
        race.getTrack(first).removeListener(original);
        race.getTrack(first).addListener(approximation);
        approximators().put(first, approximation);
        doAnswer(invocation -> {
            blocked.enterAndWait();
            return invocation.callRealMethod();
        }).when(approximation).approximate(start, end);
    }

    private GPSFixTrack<Competitor, GPSFixMoving> blockConstruction(final BlockedOperation blocked) throws Exception {
        final CourseChangeBasedTrackApproximation previous = approximators().remove(first);
        if (previous != null) {
            previous.detachFromTrack();
        }
        assertNull(approximators().get(first));
        final GPSFixTrack<Competitor, GPSFixMoving> original = race.getTrack(first);
        @SuppressWarnings("unchecked")
        final GPSFixTrack<Competitor, GPSFixMoving> track = mock(DynamicGPSFixTrack.class, delegatesTo(original));
        final Field tracksField = TrackedRaceImpl.class.getDeclaredField("tracks");
        tracksField.setAccessible(true);
        @SuppressWarnings("unchecked")
        final Map<Competitor, GPSFixTrack<Competitor, GPSFixMoving>> tracks =
                (Map<Competitor, GPSFixTrack<Competitor, GPSFixMoving>>) tracksField.get(race);
        tracks.put(first, track);
        doAnswer(invocation -> {
            blocked.enterAndWait();
            return original.getRawFixes();
        }).when(track).getRawFixes();
        return track;
    }

    @SuppressWarnings("unchecked")
    private Map<Competitor, CourseChangeBasedTrackApproximation> approximators() throws Exception {
        final Field field = TrackedRaceImpl.class.getDeclaredField("maneuverApproximators");
        field.setAccessible(true);
        return (Map<Competitor, CourseChangeBasedTrackApproximation>) field.get(race);
    }

    private void addFix(final CompetitorWithBoat competitor, final int minute) {
        race.recordFix(competitor, new GPSFixMovingImpl(
                new DegreePosition(/* latDeg */ 54.47 + minute * 0.0001, /* lngDeg */ 10.24),
                start.plus(minute * 60000L),
                new KnotSpeedWithBearingImpl(/* speedInKnots */ 1, new DegreeBearingImpl(/* bearingDeg */ 0)),
                /* optionalTrueHeading */ null));
    }

    /**
     * Distinct competitors with identical hash codes make contention on a
     * {@link java.util.concurrent.ConcurrentHashMap} bucket reproducible. The inherited identity-based
     * {@link Object#equals(Object)} keeps their tracks and approximators separate.
     */
    private static class SameHashCompetitor extends CompetitorWithBoatImpl {
        private static final long serialVersionUID = -285301065518775231L;

        SameHashCompetitor(final String name) {
            this(TrackBasedTest.createCompetitorWithBoat(name));
        }

        private SameHashCompetitor(final CompetitorWithBoat competitor) {
            super(competitor, (DynamicBoat) competitor.getBoat());
        }

        @Override
        public int hashCode() {
            return 0;
        }
    }

    private static class BlockedOperation {
        private final CountDownLatch entered = new CountDownLatch(/* count */ 1);
        private final CountDownLatch released = new CountDownLatch(/* count */ 1);

        void enterAndWait() throws InterruptedException {
            entered.countDown();
            assertTrue(released.await(/* timeout */ 20, TimeUnit.SECONDS), "The test must release the blocked operation");
        }

        void awaitEntered() throws InterruptedException {
            assertTrue(entered.await(/* timeout */ 5, TimeUnit.SECONDS), "The operation must reach the controlled blocking point");
        }

        void release() {
            released.countDown();
        }
    }
}
