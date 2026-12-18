package com.sap.sailing.domain.racelogtracking.test.impl;

import static com.sap.sse.common.Util.isEmpty;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;

import com.sap.sailing.domain.base.Competitor;
import com.sap.sailing.domain.base.Fleet;
import com.sap.sailing.domain.base.RaceColumn;
import com.sap.sailing.domain.base.impl.CourseImpl;
import com.sap.sailing.domain.base.impl.RaceDefinitionImpl;
import com.sap.sailing.domain.common.ManeuverType;
import com.sap.sailing.domain.common.TrackedRaceStatusEnum;
import com.sap.sailing.domain.common.tracking.GPSFixMoving;
import com.sap.sailing.domain.leaderboard.Leaderboard;
import com.sap.sailing.domain.maneuverhash.ManeuverRaceFingerprint;
import com.sap.sailing.domain.maneuverhash.ManeuverRaceFingerprintRegistry;
import com.sap.sailing.domain.racelog.RaceLogAndTrackedRaceResolver;
import com.sap.sailing.domain.racelogtracking.impl.fixtracker.FixLoaderAndTracker;
import com.sap.sailing.domain.racelogtracking.test.AbstractGPSFixStoreTest;
import com.sap.sailing.domain.shared.tracking.AddResult;
import com.sap.sailing.domain.tracking.Maneuver;
import com.sap.sailing.domain.tracking.TrackedRaceStatus;
import com.sap.sailing.domain.tracking.TrackingDataLoader;
import com.sap.sailing.domain.tracking.impl.AbstractRaceChangeListener;
import com.sap.sailing.domain.tracking.impl.DynamicTrackedRaceImpl;
import com.sap.sse.common.Util.Triple;
import com.sap.sse.common.impl.MillisecondsTimePoint;
import com.sap.sse.util.ThreadPoolUtil;

/** Exercises real job admission through regatta-log attachment and mapping events, not direct race.setStatus calls. */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
public class FixLoaderStatusPublicationTest extends AbstractGPSFixStoreTest {
    private final ExecutorService callers = ThreadPoolUtil.INSTANCE.createForegroundTaskThreadPoolExecutor(
            /* size */ 3, "Loader publication test");
    private final List<TrackedRaceStatusEnum> publications = new CopyOnWriteArrayList<>();
    private final AtomicInteger activeCallbacks = new AtomicInteger();
    private final AtomicBoolean overlappingCallbacks = new AtomicBoolean();
    private volatile Consumer<TrackedRaceStatusEnum> beforePublication = status -> { };
    private DynamicTrackedRaceImpl trackedRace;
    private FixLoaderAndTracker loader;

    @BeforeEach
    public void setUpRace() throws Exception {
        trackedRace = spy(createDynamicTrackedRace(boatClass, new RaceDefinitionImpl("race",
                new CourseImpl("course", Collections.emptyList()), boatClass, Collections.singletonMap(comp, boat))));
        trackedRace.setStartOfTrackingReceived(new MillisecondsTimePoint(/* millis */ 0));
        trackedRace.setEndOfTrackingReceived(new MillisecondsTimePoint(/* millis */ 1000));
        doAnswer(invocation -> {
            final TrackedRaceStatus status = invocation.getArgument(/* index */ 1);
            if (activeCallbacks.incrementAndGet() != 1) {
                overlappingCallbacks.set(true);
            }
            try {
                beforePublication.accept(status.getStatus());
                invocation.callRealMethod();
                publications.add(status.getStatus());
            } finally {
                activeCallbacks.decrementAndGet();
            }
            return null;
        }).when(trackedRace).onStatusChanged(any(TrackingDataLoader.class), any(TrackedRaceStatus.class));
        trackedRace.attachRaceLog(raceLog);
        store.storeFix(device, createFix(/* millis */ 100, /* lat */ 10, /* lng */ 20, /* knots */ 3, /* degrees */ 40));
        store.storeFix(device, createFix(/* millis */ 300, /* lat */ 10, /* lng */ 20, /* knots */ 3, /* degrees */ 40));
    }

    @AfterEach
    public void stopLoader() throws Exception {
        beforePublication = status -> { };
        if (loader != null) {
            loader.stop(/* preemptive */ true, /* willBeRemoved */ true);
            finishLoading();
        }
        callers.shutdownNow();
        assertTrue(callers.awaitTermination(/* timeout */ 5, TimeUnit.SECONDS));
    }

    @Test
    public void attachmentCanAdmitJobsWhileStatusCallbackWaitsForItsNotification() throws Exception {
        final CountDownLatch callbackEntered = new CountDownLatch(/* count */ 1);
        final CountDownLatch attachmentCompleted = new CountDownLatch(/* count */ 1);
        final AtomicBoolean firstTracking = new AtomicBoolean(/* initialValue */ true);
        beforePublication = status -> {
            if (status == TrackedRaceStatusEnum.TRACKING && firstTracking.getAndSet(/* newValue */ false)) {
                callbackEntered.countDown();
                await(attachmentCompleted);
            }
        };
        map(comp, device, /* from */ 0, /* to */ 200);
        final Future<FixLoaderAndTracker> construction = callers.submit(this::createLoader);
        try {
            await(callbackEntered);
            final Future<?> attachment = callers.submit(() -> {
                trackedRace.attachRegattaLog(regattaLog);
                attachmentCompleted.countDown();
            });
            // Before the fix, the callback retains loadingJobs and attachment cannot reach its notification.
            attachment.get(/* timeout */ 3, TimeUnit.SECONDS);
        } finally {
            attachmentCompleted.countDown();
            loader = construction.get(/* timeout */ 5, TimeUnit.SECONDS);
        }
        finishLoading();
        testNumberOfRawFixes(trackedRace.getTrack(comp), /* expected */ 1);
        assertFalse(overlappingCallbacks.get());
    }

    @Test
    public void attachmentHoldingRaceMonitorCanAdmitJobsWhileCallbackNeedsThatMonitor() throws Exception {
        final CountDownLatch raceMonitorHeld = new CountDownLatch(/* count */ 1);
        final CountDownLatch callbackEntered = new CountDownLatch(/* count */ 1);
        final AtomicBoolean firstTracking = new AtomicBoolean(/* initialValue */ true);
        beforePublication = status -> {
            if (status == TrackedRaceStatusEnum.TRACKING && firstTracking.getAndSet(/* newValue */ false)) {
                callbackEntered.countDown();
                // The same monitor needed by synchronous mark-passing restoration.
                synchronized (trackedRace) {
                    trackedRace.notifyAll();
                }
            }
        };
        map(comp, device, /* from */ 0, /* to */ 200);
        final Future<?> attachment = callers.submit(() -> {
            synchronized (trackedRace) {
                raceMonitorHeld.countDown();
                await(callbackEntered);
                trackedRace.attachRegattaLog(regattaLog);
            }
        });
        await(raceMonitorHeld);
        final Future<FixLoaderAndTracker> construction = callers.submit(this::createLoader);
        attachment.get(/* timeout */ 5, TimeUnit.SECONDS);
        loader = construction.get(/* timeout */ 5, TimeUnit.SECONDS);
        finishLoading();
        testNumberOfRawFixes(trackedRace.getTrack(comp), /* expected */ 1);
    }

    @Test
    public void pendingLoadingPublicationPreventsJobStartAndPrematureWaitCompletion() throws Exception {
        startIdleLoader();
        final CountDownLatch callbackEntered = new CountDownLatch(/* count */ 1);
        final CountDownLatch releaseCallback = new CountDownLatch(/* count */ 1);
        final AtomicBoolean firstLoading = new AtomicBoolean(/* initialValue */ true);
        beforePublication = status -> {
            if (status == TrackedRaceStatusEnum.LOADING && firstLoading.getAndSet(/* newValue */ false)) {
                callbackEntered.countDown();
                await(releaseCallback);
            }
        };
        try {
            callers.submit(() -> map(comp, device, /* from */ 0, /* to */ 200)).get(/* timeout */ 5, TimeUnit.SECONDS);
            await(callbackEntered);
            assertEquals(TrackedRaceStatusEnum.TRACKING, trackedRace.getStatus().getStatus());
            testNumberOfRawFixes(trackedRace.getTrack(comp), /* expected */ 0);
            final CountDownLatch waiterStarted = new CountDownLatch(/* count */ 1);
            final Future<?> waiter = callers.submit(() -> {
                waiterStarted.countDown();
                trackedRace.waitForLoadingToFinish();
                return null;
            });
            await(waiterStarted);
            assertThrows(TimeoutException.class, () -> waiter.get(/* timeout */ 200, TimeUnit.MILLISECONDS));
            releaseCallback.countDown();
            waiter.get(/* timeout */ 5, TimeUnit.SECONDS);
            testNumberOfRawFixes(trackedRace.getTrack(comp), /* expected */ 1);
            assertEquals(TrackedRaceStatusEnum.TRACKING, trackedRace.getStatus().getStatus());
        } finally {
            releaseCallback.countDown();
        }
    }

    @Test
    public void reentrantAdmissionIsPublishedInOrderWithoutOverlappingCallbacks() throws Exception {
        trackedRace.attachRegattaLog(regattaLog);
        final AtomicBoolean firstTracking = new AtomicBoolean(/* initialValue */ true);
        beforePublication = status -> {
            if (status == TrackedRaceStatusEnum.TRACKING && firstTracking.getAndSet(/* newValue */ false)) {
                map(comp, device, /* from */ 0, /* to */ 200);
            }
        };
        loader = createLoader();
        finishLoading();
        assertFalse(overlappingCallbacks.get());
        // Ignore repeated progress-only LOADING notifications, but retain every state transition.
        final List<TrackedRaceStatusEnum> transitions = new ArrayList<>();
        for (final TrackedRaceStatusEnum status : publications) {
            if (transitions.isEmpty() || transitions.get(transitions.size() - 1) != status) {
                transitions.add(status);
            }
        }
        assertEquals(Arrays.asList(TrackedRaceStatusEnum.LOADING, TrackedRaceStatusEnum.TRACKING,
                TrackedRaceStatusEnum.LOADING, TrackedRaceStatusEnum.TRACKING), transitions);
        testNumberOfRawFixes(trackedRace.getTrack(comp), /* expected */ 1);
    }

    @Test
    public void failedLoadingCallbackDoesNotStartItsJobOrStrandLaterUpdates() throws Exception {
        startIdleLoader();
        final AtomicBoolean failFirstLoading = new AtomicBoolean(/* initialValue */ true);
        beforePublication = status -> {
            if (status == TrackedRaceStatusEnum.LOADING && failFirstLoading.getAndSet(/* newValue */ false)) {
                throw new IllegalStateException("deliberate status callback failure");
            }
        };
        map(comp, device, /* from */ 0, /* to */ 200);
        finishLoading();
        assertFalse(failFirstLoading.get());
        testNumberOfRawFixes(trackedRace.getTrack(comp), /* expected */ 0);
        map(comp, device, /* from */ 200, /* to */ 400);
        finishLoading();
        testNumberOfRawFixes(trackedRace.getTrack(comp), /* expected */ 1);
        assertEquals(TrackedRaceStatusEnum.TRACKING, trackedRace.getStatus().getStatus());
    }

    @Test
    public void nonPreemptiveStopReturnsDuringPublicationAndDrainsAdmittedJob() throws Exception {
        startIdleLoader();
        final CountDownLatch callbackEntered = new CountDownLatch(/* count */ 1);
        final CountDownLatch releaseCallback = new CountDownLatch(/* count */ 1);
        final AtomicBoolean firstLoading = new AtomicBoolean(/* initialValue */ true);
        beforePublication = status -> {
            if (status == TrackedRaceStatusEnum.LOADING && firstLoading.getAndSet(/* newValue */ false)) {
                callbackEntered.countDown();
                await(releaseCallback);
            }
        };
        try {
            map(comp, device, /* from */ 0, /* to */ 200);
            await(callbackEntered);
            callers.submit(() -> loader.stop(/* preemptive */ false, /* willBeRemoved */ false))
                    .get(/* timeout */ 5, TimeUnit.SECONDS);
            releaseCallback.countDown();
            finishLoading();
            testNumberOfRawFixes(trackedRace.getTrack(comp), /* expected */ 1);
            assertEquals(TrackedRaceStatusEnum.FINISHED, trackedRace.getStatus().getStatus());
        } finally {
            releaseCallback.countDown();
        }
    }

    @Test
    public void trackingResumptionWaitsForExpectedRaceLogAttachment() throws Exception {
        final CountDownLatch waitEntered = new CountDownLatch(/* count */ 1);
        final ManeuverRaceFingerprintRegistry registry = requireRaceLogAttachment(waitEntered);
        final Future<?> completion;
        try {
            loader = createLoader();
            await(waitEntered);
            completion = callers.submit(() -> {
                loader.waitForPendingJobs();
                return null;
            });
            assertThrows(TimeoutException.class, () -> completion.get(/* timeout */ 200, TimeUnit.MILLISECONDS));
            assertTrue(isEmpty(trackedRace.getAttachedRaceLogs()));
            verify(registry, never()).getManeuverRaceFingerprint(any());
            assertEquals(Collections.singletonList(TrackedRaceStatusEnum.LOADING), publications);
        } finally {
            // Release the real wait even if an assertion fails, so no publisher is stranded in the shared pool.
            trackedRace.attachRaceLog(raceLog);
        }
        completion.get(/* timeout */ 5, TimeUnit.SECONDS);
        verify(registry).getManeuverRaceFingerprint(any());
        verify(registry).loadManeuvers(any(), any());
        assertEquals(Arrays.asList(TrackedRaceStatusEnum.LOADING, TrackedRaceStatusEnum.TRACKING), publications);
        assertEquals(TrackedRaceStatusEnum.TRACKING, trackedRace.getStatus().getStatus());
    }

    @Test
    public void removalDiscardsQueuedResumptionBeforeItCanWaitForUnattachedLogs() throws Exception {
        assertRemovalDiscardsQueuedResumption(/* queueFinished */ false);
    }

    @Test
    public void removalDiscardsQueuedFinishedBeforeItCanWaitForUnattachedLogs() throws Exception {
        assertRemovalDiscardsQueuedResumption(/* queueFinished */ true);
    }

    private void assertRemovalDiscardsQueuedResumption(final boolean queueFinished) throws Exception {
        final CountDownLatch waitEntered = new CountDownLatch(/* count */ 1);
        final ManeuverRaceFingerprintRegistry registry = requireRaceLogAttachment(waitEntered);
        final CountDownLatch callbackEntered = new CountDownLatch(/* count */ 1);
        final CountDownLatch releaseCallback = new CountDownLatch(/* count */ 1);
        final AtomicBoolean firstLoading = new AtomicBoolean(/* initialValue */ true);
        beforePublication = status -> {
            if (status == TrackedRaceStatusEnum.LOADING && firstLoading.getAndSet(/* newValue */ false)) {
                callbackEntered.countDown();
                await(releaseCallback);
            }
        };
        try {
            loader = createLoader();
            await(callbackEntered);
            if (queueFinished) {
                // The publisher is held at LOADING; ordinary stop queues FINISHED behind the initial TRACKING.
                // Removal must discard both idle states before either can enter the real missing-log wait.
                loader.stop(/* preemptive */ false, /* willBeRemoved */ false);
            }
            loader.stop(/* preemptive */ true, /* willBeRemoved */ true);
            releaseCallback.countDown();
            finishLoading();
            assertEquals(Arrays.asList(TrackedRaceStatusEnum.LOADING, TrackedRaceStatusEnum.REMOVED), publications);
            assertEquals(TrackedRaceStatusEnum.REMOVED, trackedRace.getStatus().getStatus());
            assertTrue(isEmpty(trackedRace.getAttachedRaceLogs()));
            assertEquals(/* expected */ 1L, waitEntered.getCount());
            verify(registry, never()).getManeuverRaceFingerprint(any());
        } finally {
            releaseCallback.countDown();
            // If filtering regresses, publication may be waiting for this log; let it finish during cleanup.
            trackedRace.attachRaceLog(raceLog);
        }
    }

    @Test
    public void trackingCallbackRejectsWaitEvenAfterNestedStatusNotification() throws Exception {
        assertStatusCallbackWaitIsRejected(TrackedRaceStatusEnum.TRACKING);
    }

    @Test
    public void finishedCallbackRejectsWaitAfterLoaderHasBeenUnregistered() throws Exception {
        assertStatusCallbackWaitIsRejected(TrackedRaceStatusEnum.FINISHED);
    }

    private void assertStatusCallbackWaitIsRejected(final TrackedRaceStatusEnum callbackStatus) throws Exception {
        startIdleLoader();
        try (final CallbackWaitCheck check = new CallbackWaitCheck()) {
            final AtomicBoolean firstCallback = new AtomicBoolean(/* initialValue */ true);
            final AbstractRaceChangeListener listener = new AbstractRaceChangeListener() {
                @Override
                public void statusChanged(final TrackedRaceStatus newStatus, final TrackedRaceStatus oldStatus) {
                    if (newStatus.getStatus() == callbackStatus && firstCallback.getAndSet(/* newValue */ false)) {
                        // Returning from a nested status notification must not clear the outer callback marker.
                        trackedRace.setStatus(newStatus);
                        check.record(trackedRace::waitForLoadingToFinish);
                    }
                }
            };
            trackedRace.addListener(listener);
            try {
                if (callbackStatus == TrackedRaceStatusEnum.FINISHED) {
                    loader.stop(/* preemptive */ false, /* willBeRemoved */ false);
                } else {
                    map(comp, device, /* from */ 0, /* to */ 200);
                }
                check.assertRejectedWith("synchronous status publication");
                finishLoading();
            } finally {
                trackedRace.removeListener(listener);
            }
        }
        // An ordinary caller can wait again after status notification has returned on its own thread.
        trackedRace.setStatus(trackedRace.getStatus());
        trackedRace.waitForLoadingToFinish();
    }

    @Test
    public void statusPublisherRejectsDirectLoaderWait() throws Exception {
        startIdleLoader();
        try (final CallbackWaitCheck check = new CallbackWaitCheck()) {
            beforePublication = status -> {
                if (status == TrackedRaceStatusEnum.LOADING) {
                    check.record(loader::waitForPendingJobs);
                }
            };
            map(comp, device, /* from */ 0, /* to */ 200);
            check.assertRejectedWith("status publisher");
            finishLoading();
        }
    }

    @Test
    public void fixLoadingCallbackRejectsWaitingForItsOwnJob() throws Exception {
        startIdleLoader();
        try (final CallbackWaitCheck check = new CallbackWaitCheck()) {
            final AbstractRaceChangeListener listener = new AbstractRaceChangeListener() {
                @Override
                public void competitorPositionChanged(final GPSFixMoving fix, final Competitor competitor,
                        final AddResult addedOrReplaced) {
                    check.record(trackedRace::waitForLoadingToFinish);
                }
            };
            trackedRace.addListener(listener);
            try {
                map(comp, device, /* from */ 0, /* to */ 200);
                check.assertRejectedWith("fix-loading job");
                finishLoading();
                testNumberOfRawFixes(trackedRace.getTrack(comp), /* expected */ 1);
            } finally {
                trackedRace.removeListener(listener);
            }
        }
    }

    @Test
    public void waitingWhileHoldingRaceOrStatusMonitorIsRejected() throws Exception {
        assertWaitingAssertionsEnabled();
        startIdleLoader();
        synchronized (trackedRace) {
            final AssertionError failure = assertThrows(AssertionError.class, trackedRace::waitForLoadingToFinish);
            assertTrue(failure.getMessage().contains("tracked race monitor"));
        }
        trackedRace.runSynchronizedOnStatus(() -> {
            final AssertionError failure = assertThrows(AssertionError.class, trackedRace::waitForLoadingToFinish);
            assertTrue(failure.getMessage().contains("race status monitor"));
        });
        trackedRace.waitForLoadingToFinish();
    }

    private static void assertWaitingAssertionsEnabled() {
        assertTrue(DynamicTrackedRaceImpl.class.desiredAssertionStatus(), "Run these tests with -ea");
        assertTrue(FixLoaderAndTracker.class.desiredAssertionStatus(), "Run these tests with -ea");
    }

    /** Captures callback failures on the test thread and interrupts a self-wait if its assertion regresses. */
    private static class CallbackWaitCheck implements AutoCloseable {
        private final AtomicBoolean attempted = new AtomicBoolean();
        private final AtomicReference<Thread> callbackThread = new AtomicReference<>();
        private final CompletableFuture<AssertionError> rejection = new CompletableFuture<>();

        private CallbackWaitCheck() {
            assertWaitingAssertionsEnabled();
        }

        private void record(final Executable wait) {
            if (attempted.compareAndSet(/* expectedValue */ false, /* newValue */ true)) {
                callbackThread.set(Thread.currentThread());
                try {
                    rejection.complete(assertThrows(AssertionError.class, wait));
                } catch (final Throwable failure) {
                    rejection.completeExceptionally(failure);
                } finally {
                    callbackThread.set(/* newValue */ null);
                }
            }
        }

        private void assertRejectedWith(final String message) throws Exception {
            assertTrue(rejection.get(/* timeout */ 5, TimeUnit.SECONDS).getMessage().contains(message));
        }

        @Override
        public void close() {
            final Thread thread = callbackThread.get();
            if (!rejection.isDone() && thread != null) {
                thread.interrupt();
            }
        }
    }

    private ManeuverRaceFingerprintRegistry requireRaceLogAttachment(final CountDownLatch waitEntered) {
        trackedRace.detachRaceLog(raceLog.getId());
        final Triple<Leaderboard, RaceColumn, Fleet> expectedLink = new Triple<>(mock(Leaderboard.class),
                mock(RaceColumn.class), mock(Fleet.class));
        final RaceLogAndTrackedRaceResolver resolver = trackedRace.getRaceLogResolver();
        doAnswer(invocation -> {
            // Called from the real waitForAllRaceLogsAttached(), reached through maneuver-cache resumption.
            waitEntered.countDown();
            return Collections.singletonList(expectedLink);
        }).when(resolver).getColumnsWithRaceLogForTrackedRace(any());
        final ManeuverRaceFingerprintRegistry registry = mock(ManeuverRaceFingerprintRegistry.class);
        final ManeuverRaceFingerprint fingerprint = mock(ManeuverRaceFingerprint.class);
        when(registry.getManeuverRaceFingerprint(any())).thenReturn(fingerprint);
        when(fingerprint.matches(any())).thenReturn(/* value */ true);
        // A usable cached maneuver avoids starting unrelated asynchronous recalculation after the wait completes.
        final Maneuver maneuver = mock(Maneuver.class);
        when(maneuver.getType()).thenReturn(ManeuverType.TACK);
        when(registry.loadManeuvers(any(), any())).thenReturn(Collections.singletonMap(comp,
                Collections.singletonList(maneuver)));
        trackedRace.setManeuverRaceFingerprintRegistry(registry);
        return registry;
    }

    private FixLoaderAndTracker createLoader() {
        return new FixLoaderAndTracker(trackedRace, store, /* sensorFixMapperFactory */ null,
                /* removeOutliersFromCompetitorTracks */ false);
    }

    private void startIdleLoader() throws Exception {
        trackedRace.attachRegattaLog(regattaLog);
        loader = createLoader();
        finishLoading();
    }

    private void finishLoading() throws Exception {
        callers.submit(() -> {
            loader.waitForPendingJobs();
            trackedRace.waitForLoadingToFinish();
            return null;
        }).get(/* timeout */ 5, TimeUnit.SECONDS);
    }

    private static void await(final CountDownLatch latch) {
        try {
            assertTrue(latch.await(/* timeout */ 10, TimeUnit.SECONDS), "Timed out waiting for test coordination");
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
