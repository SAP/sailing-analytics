package com.sap.sailing.domain.racelogtracking.test.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sap.sailing.domain.base.impl.CourseImpl;
import com.sap.sailing.domain.base.impl.RaceDefinitionImpl;
import com.sap.sailing.domain.common.TrackedRaceStatusEnum;
import com.sap.sailing.domain.racelogtracking.impl.fixtracker.FixLoaderAndTracker;
import com.sap.sailing.domain.racelogtracking.test.AbstractGPSFixStoreTest;
import com.sap.sailing.domain.tracking.TrackedRaceStatus;
import com.sap.sailing.domain.tracking.TrackingDataLoader;
import com.sap.sailing.domain.tracking.impl.DynamicTrackedRaceImpl;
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
    public void removalDiscardsQueuedResumptionBeforeItCanWaitForUnattachedLogs() throws Exception {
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
            loader.stop(/* preemptive */ true, /* willBeRemoved */ true);
            releaseCallback.countDown();
            finishLoading();
            assertEquals(Arrays.asList(TrackedRaceStatusEnum.LOADING, TrackedRaceStatusEnum.REMOVED), publications);
            assertEquals(TrackedRaceStatusEnum.REMOVED, trackedRace.getStatus().getStatus());
        } finally {
            releaseCallback.countDown();
        }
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
