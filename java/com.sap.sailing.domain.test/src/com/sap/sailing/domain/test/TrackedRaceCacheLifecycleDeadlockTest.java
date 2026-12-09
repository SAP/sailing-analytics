package com.sap.sailing.domain.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sap.sailing.domain.abstractlog.impl.LogEventAuthorImpl;
import com.sap.sailing.domain.abstractlog.race.RaceLog;
import com.sap.sailing.domain.abstractlog.race.impl.RaceLogImpl;
import com.sap.sailing.domain.abstractlog.race.impl.RaceLogStartOfTrackingEventImpl;
import com.sap.sailing.domain.base.Competitor;
import com.sap.sailing.domain.base.CompetitorWithBoat;
import com.sap.sailing.domain.base.Mark;
import com.sap.sailing.domain.common.TrackedRaceStatusEnum;
import com.sap.sailing.domain.common.tracking.GPSFixMoving;
import com.sap.sailing.domain.maneuverhash.ManeuverRaceFingerprintRegistry;
import com.sap.sailing.domain.maneuverhash.SerializableManeuverCache;
import com.sap.sailing.domain.maneuverhash.impl.ManeuverCacheDelegate;
import com.sap.sailing.domain.markpassingcalculation.MarkPassingCalculator;
import com.sap.sailing.domain.racelog.RaceLogAndTrackedRaceResolver;
import com.sap.sailing.domain.tracking.DynamicGPSFixTrack;
import com.sap.sailing.domain.tracking.GPSFixTrack;
import com.sap.sailing.domain.tracking.impl.AbstractRaceChangeListener;
import com.sap.sailing.domain.tracking.impl.DynamicTrackedRaceImpl;
import com.sap.sailing.domain.tracking.impl.GPSFixTrackImpl;
import com.sap.sailing.domain.tracking.impl.MaxSpeedCache;
import com.sap.sailing.domain.tracking.impl.TrackedRaceImpl;
import com.sap.sailing.domain.tracking.impl.TrackedRaceStatusImpl;
import com.sap.sse.common.TimePoint;
import com.sap.sse.common.Util;
import com.sap.sse.common.Util.Triple;

/**
 * Exercises cache lifecycle calls made while a previous transition needs an attachment callback or an external
 * monitor. The controlled pauses reproduce the wait dependencies without leaving deadlocked threads behind on a
 * failing implementation. Real tracked-race attachment, status, mark-passing updates and track cache resets are used;
 * mocks isolate persistent-cache access and the loading callback normally provided by FixLoaderAndTracker.
 * The overlap tests also check that moving callbacks outside the lifecycle lock cannot let an obsolete resumption
 * reopen approximation or skip the validity reset required by an intervening load.
 */
@Timeout(30)
public class TrackedRaceCacheLifecycleDeadlockTest {
    private final TimePoint start = TimePoint.of(/* millis */ 1000000);
    private final CompetitorWithBoat competitor = TrackBasedTest.createCompetitorWithBoat("Lifecycle competitor");
    private final ExecutorService executor = Executors.newFixedThreadPool(/* nThreads */ 2);
    private final MarkPassingCalculator markPassingCalculator = mock(MarkPassingCalculator.class);
    private final SerializableManeuverCache maneuverCache = mock(SerializableManeuverCache.class);
    private DynamicTrackedRaceImpl race;

    @BeforeEach
    public void setUp() throws Exception {
        race = TrackBasedTest.createTestTrackedRace("Regatta", "Race", "505",
                TrackBasedTest.createCompetitorAndBoatsMap(competitor), start, /* useMarkPassingCalculator */ false);
        race.getManeuvers(competitor, /* waitForLatest */ true);
        setField("maneuverCache", maneuverCache);
        setField("markPassingCalculator", markPassingCalculator);
        setStatus(TrackedRaceStatusEnum.LOADING);
    }

    @AfterEach
    public void tearDown() throws InterruptedException {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(/* timeout */ 5, TimeUnit.SECONDS), "No worker may remain blocked");
    }

    @Test
    public void raceLogAttachmentCanChangeLoadingStatusWhileResumptionWaitsForIt() throws Exception {
        race = spy(race);
        final CountDownLatch waitingForLog = new CountDownLatch(/* count */ 1);
        doAnswer(invocation -> {
            final Object attached = invocation.callRealMethod();
            waitingForLog.countDown();
            return attached;
        }).when(race).getAttachedRaceLogs();
        final RaceLogAndTrackedRaceResolver resolver = mock(RaceLogAndTrackedRaceResolver.class);
        when(resolver.getColumnsWithRaceLogForTrackedRace(race.getRaceIdentifier())).thenReturn(
                Collections.singletonList(new Triple<>(/* a */ null, /* b */ null, /* c */ null)));
        race.setRaceLogResolver(resolver);
        setField("maneuverCache", new ManeuverCacheDelegate(race, mock(ManeuverRaceFingerprintRegistry.class)));
        final AtomicBoolean loadingCallbackRan = new AtomicBoolean();
        race.addListener(new AbstractRaceChangeListener() {
            @Override
            public void startOfTrackingChanged(final TimePoint oldStart, final TimePoint newStart) {
                // Mirrors the loader's synchronous response to extending the tracking interval.
                setStatus(TrackedRaceStatusEnum.LOADING);
                loadingCallbackRan.set(true);
            }
        });
        final RaceLog log = new RaceLogImpl("attachment-needed-by-resumption");
        log.add(new RaceLogStartOfTrackingEventImpl(start.minus(/* milliseconds */ 60000),
                new LogEventAuthorImpl("Lifecycle test", /* priority */ 0), /* pPassId */ 0));
        final Future<?> resuming = executor.submit(() -> setStatus(TrackedRaceStatusEnum.TRACKING));
        try {
            await(waitingForLog);
            final Future<?> attaching = executor.submit(() -> race.attachRaceLog(log));
            attaching.get(/* timeout */ 5, TimeUnit.SECONDS);
            resuming.get(/* timeout */ 5, TimeUnit.SECONDS);
            assertTrue(loadingCallbackRan.get());
            assertSuspended();
        } finally {
            // The old implementation waits forever for notification; interruption releases its wait and lock.
            resuming.cancel(/* mayInterruptIfRunning */ true);
        }
    }

    @Test
    public void raceMonitorOwnerCanRequestLoadingDuringMarkPassingRestoration() throws Exception {
        final CountDownLatch raceMonitorHeld = new CountDownLatch(/* count */ 1);
        final CountDownLatch restoring = new CountDownLatch(/* count */ 1);
        final CountDownLatch allowRestore = new CountDownLatch(/* count */ 1);
        final AtomicBoolean performUpdate = new AtomicBoolean();
        doAnswer(invocation -> {
            restoring.countDown();
            await(allowRestore);
            if (performUpdate.get()) {
                // The registry-hit path uses this real update, whose updated() call needs the race monitor.
                race.updateMarkPassings(competitor, Collections.emptyList());
            }
            return null;
        }).when(markPassingCalculator).resume();
        final Future<?> callback = executor.submit(() -> {
            synchronized (race) {
                raceMonitorHeld.countDown();
                await(restoring);
                setStatus(TrackedRaceStatusEnum.LOADING);
            }
            return null;
        });
        await(raceMonitorHeld);
        final Future<?> resuming = executor.submit(() -> setStatus(TrackedRaceStatusEnum.TRACKING));
        try {
            callback.get(/* timeout */ 5, TimeUnit.SECONDS);
            performUpdate.set(true);
        } finally {
            // On failure skip the monitor-taking update so the regression does not strand either worker.
            allowRestore.countDown();
        }
        resuming.get(/* timeout */ 5, TimeUnit.SECONDS);
        assertSuspended();
        verify(maneuverCache, never()).resume();
    }

    @Test
    public void newerSuspensionWinsOverTrackResetAlreadyInProgress() throws Exception {
        final CountDownLatch reset = new CountDownLatch(/* count */ 1);
        final CountDownLatch release = new CountDownLatch(/* count */ 1);
        final GPSFixTrack<Competitor, GPSFixMoving> track = blockFirstTrackReset(reset, release);
        final Future<?> resuming = executor.submit(() -> setStatus(TrackedRaceStatusEnum.TRACKING));
        try {
            await(reset);
            executor.submit(race::suspendAllCachesNotUpdatingWhileLoading).get(/* timeout */ 5, TimeUnit.SECONDS);
            assertTrue(Util.isEmpty(race.approximate(competitor, start, start.plus(/* milliseconds */ 1000))));
        } finally {
            release.countDown();
        }
        resuming.get(/* timeout */ 5, TimeUnit.SECONDS);
        assertSuspended();
        verify(track).suspendValidityAndMaxSpeedCaching();
        verify(maneuverCache, never()).resume();
    }

    @Test
    public void interveningSuspendAndResumeRequiresAnotherTrackReset() throws Exception {
        final CountDownLatch reset = new CountDownLatch(/* count */ 1);
        final CountDownLatch release = new CountDownLatch(/* count */ 1);
        final GPSFixTrack<Competitor, GPSFixMoving> track = blockFirstTrackReset(reset, release);
        final Future<?> resuming = executor.submit(() -> setStatus(TrackedRaceStatusEnum.TRACKING));
        try {
            await(reset);
            executor.submit(() -> {
                race.suspendAllCachesNotUpdatingWhileLoading();
                race.resumeAllCachesNotUpdatingWhileLoading();
            }).get(/* timeout */ 5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
        resuming.get(/* timeout */ 5, TimeUnit.SECONDS);
        verify(track, times(/* wantedNumberOfInvocations */ 2)).resumeValidityAndMaxSpeedCaching();
        assertFalse(readRaceBoolean("cachesSuspended"));
        verify(maneuverCache).resume();
        for (final Mark mark : race.getMarks()) {
            assertEquals(/* expected */ 1, countMaxSpeedListeners(race.getOrCreateTrack(mark)),
                    "Repeating a reset must replace the old max-speed listener, not accumulate listeners");
        }
    }

    @Test
    public void reentrantLoadingCallbackSupersedesRemainingResumptionPhases() throws Exception {
        doAnswer(invocation -> {
            setStatus(TrackedRaceStatusEnum.LOADING);
            return null;
        }).when(markPassingCalculator).resume();
        setStatus(TrackedRaceStatusEnum.TRACKING);
        assertSuspended();
        verify(markPassingCalculator, times(/* wantedNumberOfInvocations */ 2)).suspend();
        verify(maneuverCache, never()).resume();
    }

    @Test
    public void failedTransitionReleasesOwnershipAndCanBeRetried() throws Exception {
        final AtomicInteger attempts = new AtomicInteger();
        doAnswer(invocation -> {
            if (attempts.getAndIncrement() == 0) {
                throw new IllegalStateException("Test restoration failure");
            }
            return null;
        }).when(markPassingCalculator).resume();
        assertThrows(IllegalStateException.class, () -> setStatus(TrackedRaceStatusEnum.TRACKING));
        assertTrue(readRaceBoolean("cachesSuspended"));
        setStatus(TrackedRaceStatusEnum.TRACKING);
        assertEquals(/* expected */ 2, attempts.get());
        assertFalse(readRaceBoolean("cachesSuspended"));
        verify(maneuverCache).resume();
    }

    private GPSFixTrack<Competitor, GPSFixMoving> blockFirstTrackReset(final CountDownLatch reset,
            final CountDownLatch release) throws Exception {
        final GPSFixTrack<Competitor, GPSFixMoving> original = race.getTrack(competitor);
        @SuppressWarnings("unchecked")
        final GPSFixTrack<Competitor, GPSFixMoving> track = mock(DynamicGPSFixTrack.class, delegatesTo(original));
        final AtomicBoolean firstReset = new AtomicBoolean(/* initialValue */ true);
        doAnswer(invocation -> {
            original.resumeValidityAndMaxSpeedCaching();
            if (firstReset.getAndSet(false)) {
                reset.countDown();
                await(release);
            }
            return null;
        }).when(track).resumeValidityAndMaxSpeedCaching();
        final Field field = TrackedRaceImpl.class.getDeclaredField("tracks");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        final Map<Competitor, GPSFixTrack<Competitor, GPSFixMoving>> tracks =
                (Map<Competitor, GPSFixTrack<Competitor, GPSFixMoving>>) field.get(race);
        tracks.put(competitor, track);
        return track;
    }

    private void assertSuspended() throws Exception {
        assertTrue(readRaceBoolean("cachesSuspended"));
        for (final Mark mark : race.getMarks()) {
            final Field field = GPSFixTrackImpl.class.getDeclaredField("validityCachingSuspended");
            field.setAccessible(true);
            assertTrue(field.getBoolean(race.getOrCreateTrack(mark)),
                    "An obsolete resumption must not leave mark validity caching enabled");
        }
    }

    private boolean readRaceBoolean(final String name) throws Exception {
        final Field field = TrackedRaceImpl.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getBoolean(race);
    }

    private int countMaxSpeedListeners(final GPSFixTrack<?, ?> track) throws Exception {
        final Method method = GPSFixTrackImpl.class.getDeclaredMethod("getListeners");
        method.setAccessible(true);
        int result = 0;
        for (final Object listener : (Iterable<?>) method.invoke(track)) {
            if (listener instanceof MaxSpeedCache) {
                result++;
            }
        }
        return result;
    }

    private void setField(final String name, final Object value) throws Exception {
        final Field field = TrackedRaceImpl.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(race, value);
    }

    private void setStatus(final TrackedRaceStatusEnum status) {
        race.setStatus(new TrackedRaceStatusImpl(status, /* loadingProgress */ 1));
    }

    private static void await(final CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(/* timeout */ 10, TimeUnit.SECONDS), "The controlled operation must reach its next phase");
    }
}
