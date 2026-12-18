package com.sap.sailing.domain.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.sap.sailing.domain.base.Competitor;
import com.sap.sailing.domain.base.CompetitorWithBoat;
import com.sap.sailing.domain.base.DomainFactory;
import com.sap.sailing.domain.base.Mark;
import com.sap.sailing.domain.common.TrackedRaceStatusEnum;
import com.sap.sailing.domain.common.tracking.GPSFixMoving;
import com.sap.sailing.domain.common.tracking.impl.GPSFixMovingImpl;
import com.sap.sailing.domain.markpassingcalculation.MarkPassingCalculator;
import com.sap.sailing.domain.tracking.GPSFixTrack;
import com.sap.sailing.domain.tracking.TrackedRaceWithWindEssentials;
import com.sap.sailing.domain.tracking.impl.CourseChangeBasedTrackApproximation;
import com.sap.sailing.domain.tracking.impl.DynamicTrackedRaceImpl;
import com.sap.sailing.domain.tracking.impl.GPSFixTrackImpl;
import com.sap.sailing.domain.tracking.impl.MaxSpeedCache;
import com.sap.sailing.domain.tracking.impl.TrackedRaceImpl;
import com.sap.sailing.domain.tracking.impl.TrackedRaceStatusImpl;
import com.sap.sse.common.TimePoint;
import com.sap.sse.common.impl.DegreeBearingImpl;
import com.sap.sse.common.impl.DegreePosition;
import com.sap.sse.common.impl.KnotSpeedWithBearingImpl;
import com.sap.sse.concurrent.LockUtil;
import com.sap.sse.concurrent.NamedReentrantReadWriteLock;

/**
 * Initial replication may observe race status, component-cache flags and track-listener snapshots at different
 * stages of a primary-side transition. These tests deliberately stop those transitions at the inconsistent
 * boundaries and restore a real race graph. The replica must derive suspension ownership from its restored
 * status, normalize both competitor and mark caches, and rebuild race-owned approximators without retaining
 * primary-side listeners. All controlled pauses are released in finally blocks, including on assertion failure.
 */
@Timeout(30)
public class TrackedRaceCacheSerializationTest {
    private final TimePoint start = TimePoint.of(/* millis */ 1000000);
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private CompetitorWithBoat competitor;
    private DynamicTrackedRaceImpl race;

    @BeforeEach
    public void setUp() throws Exception {
        competitor = TrackBasedTest.createCompetitorWithBoat("Replica cache test");
        race = TrackBasedTest.createTestTrackedRace("Regatta", "Race", "505",
                TrackBasedTest.createCompetitorAndBoatsMap(competitor), start, /* useMarkPassingCalculator */ false);
        for (final Mark mark : race.getMarks()) {
            race.getOrCreateTrack(mark);
        }
        for (int minute = 0; minute < 6; minute++) {
            race.recordFix(competitor, new GPSFixMovingImpl(
                    new DegreePosition(/* latDeg */ 54.47 + minute * 0.0001, /* lngDeg */ 10.24),
                    start.plus(minute * 60000L),
                    new KnotSpeedWithBearingImpl(/* speedInKnots */ 1, new DegreeBearingImpl(/* bearingDeg */ 0)),
                    /* optionalTrueHeading */ null));
        }
        race.getManeuvers(competitor, /* waitForLatest */ true);
        race.approximate(competitor, start, start.plus(/* milliseconds */ 600000));
        assertNotNull(approximators(race).get(competitor));
    }

    @AfterEach
    public void tearDown() throws InterruptedException {
        executor.shutdownNow();
        assertTrue(executor.awaitTermination(/* timeout */ 5, TimeUnit.SECONDS), "No worker may remain blocked");
    }

    @Test
    public void loadingStatusSerializedBeforeSuspensionStillOwnsOneReplicaAcquisition() throws Exception {
        final CountDownLatch statusAssigned = new CountDownLatch(/* count */ 1);
        final CountDownLatch allowSuspension = new CountDownLatch(/* count */ 1);
        final PausingLoadingStatus status = new PausingLoadingStatus(() -> {
            statusAssigned.countDown();
            await(allowSuspension);
        });
        final Future<?> changingStatus = executor.submit(() -> race.setStatus(status));
        final DynamicTrackedRaceImpl copy;
        try {
            await(statusAssigned);
            assertSame(status, race.getStatus(), "Pause after assignment and before acquiring suspension");
            assertFalse(readBoolean(TrackedRaceImpl.class, race, "cachesSuspended"));
            copy = copyRace();
        } finally {
            allowSuspension.countDown();
            changingStatus.get(/* timeout */ 10, TimeUnit.SECONDS);
        }
        adopt(copy);
        assertComponentCaches(/* suspended */ true);
        assertTrue(approximators(race).isEmpty());
        setStatus(TrackedRaceStatusEnum.TRACKING);
        assertComponentCaches(/* suspended */ false);
        assertRebuiltApproximator();
    }

    @Test
    public void activeReplicaResetsTrackSuspensionEvenWhenRaceGateWasOpen() throws Exception {
        setStatus(TrackedRaceStatusEnum.TRACKING);
        race.getTrack(competitor).suspendValidityAndMaxSpeedCaching();
        for (final Mark mark : race.getMarks()) {
            race.getOrCreateTrack(mark).suspendValidityAndMaxSpeedCaching();
        }
        final long oldVersion = race.getTrack(competitor).getFixesAndValidityVersion();
        assertFalse(readBoolean(TrackedRaceImpl.class, race, "cachesSuspended"));
        adopt(copyRace());
        assertComponentCaches(/* suspended */ false);
        assertTrue(race.getTrack(competitor).getFixesAndValidityVersion() > oldVersion,
                "Restoration must invalidate serialized fix-validity results, not only flip the race gate");
        assertRebuiltApproximator();
    }

    @Test
    public void activeReplicaDoesNotInheritNestedImportScopes() throws Exception {
        setStatus(TrackedRaceStatusEnum.TRACKING);
        race.suspendAllCachesNotUpdatingWhileLoading();
        race.suspendAllCachesNotUpdatingWhileLoading();
        adopt(copyRace());
        assertComponentCaches(/* suspended */ false);
        assertRebuiltApproximator();
    }

    @Test
    public void loadingReplicaResumesDespiteNestedPrimaryImportScopes() throws Exception {
        setStatus(TrackedRaceStatusEnum.LOADING);
        race.suspendAllCachesNotUpdatingWhileLoading();
        race.suspendAllCachesNotUpdatingWhileLoading();
        adopt(copyRace());
        assertComponentCaches(/* suspended */ true);
        setStatus(TrackedRaceStatusEnum.TRACKING);
        assertComponentCaches(/* suspended */ false);
        assertRebuiltApproximator();
    }

    @Test
    public void initializationResumptionHonorsReentrantLoadingRequest() throws Exception {
        setStatus(TrackedRaceStatusEnum.TRACKING);
        final DynamicTrackedRaceImpl copy = copyRace();
        final MarkPassingCalculator calculator = mock(MarkPassingCalculator.class);
        final Field calculatorField = TrackedRaceImpl.class.getDeclaredField("markPassingCalculator");
        calculatorField.setAccessible(true);
        calculatorField.set(copy, calculator);
        doAnswer(invocation -> {
            copy.setStatus(new TrackedRaceStatusImpl(TrackedRaceStatusEnum.LOADING, /* loadingProgress */ 0));
            return null;
        }).when(calculator).resume();
        adopt(copy);
        assertEquals(TrackedRaceStatusEnum.LOADING, race.getStatus().getStatus());
        assertComponentCaches(/* suspended */ true);
        assertTrue(approximators(race).isEmpty());
    }

    @Test
    public void removedReplicaStaysSuspendedEvenIfSourceCachesWereActive() throws Exception {
        setStatus(TrackedRaceStatusEnum.REMOVED);
        assertFalse(readBoolean(TrackedRaceImpl.class, race, "cachesSuspended"));
        adopt(copyRace());
        assertComponentCaches(/* suspended */ true);
        race.approximate(competitor, start, start.plus(/* milliseconds */ 600000));
        assertTrue(approximators(race).isEmpty());
    }

    @Test
    public void importRetirementCannotSerializeAnOrphanedListener() throws Exception {
        assertSerializationDuringRetirement(/* loading */ false);
    }

    @Test
    public void loadingRetirementCannotSerializeAnOrphanedListener() throws Exception {
        assertSerializationDuringRetirement(/* loading */ true);
    }

    private void assertSerializationDuringRetirement(final boolean loading) throws Exception {
        final CourseChangeBasedTrackApproximation original = approximators(race).get(competitor);
        final CourseChangeBasedTrackApproximation retiring = spy(original);
        final GPSFixTrack<Competitor, GPSFixMoving> track = race.getTrack(competitor);
        track.removeListener(original);
        track.addListener(retiring);
        approximators(race).put(competitor, retiring);
        final CountDownLatch removedFromMap = new CountDownLatch(/* count */ 1);
        final CountDownLatch allowDetachment = new CountDownLatch(/* count */ 1);
        doAnswer(invocation -> {
            removedFromMap.countDown();
            await(allowDetachment);
            return invocation.callRealMethod();
        }).when(retiring).detachFromTrack();
        final Future<?> suspending = executor.submit(() -> {
            if (loading) {
                setStatus(TrackedRaceStatusEnum.LOADING);
            } else {
                race.suspendAllCachesNotUpdatingWhileLoading();
            }
        });
        final DynamicTrackedRaceImpl copy;
        try {
            await(removedFromMap);
            assertTrue(approximators(race).isEmpty());
            assertEquals(/* expected */ 1, countListeners(track, CourseChangeBasedTrackApproximation.class));
            copy = copyRace();
            assertEquals(/* expected */ 0,
                    countListeners(copy.getTrack(copy.getRace().getCompetitors().iterator().next()), CourseChangeBasedTrackApproximation.class));
        } finally {
            allowDetachment.countDown();
            suspending.get(/* timeout */ 10, TimeUnit.SECONDS);
        }
        adopt(copy);
        if (loading) {
            assertComponentCaches(/* suspended */ true);
            setStatus(TrackedRaceStatusEnum.TRACKING);
        }
        assertComponentCaches(/* suspended */ false);
        assertRebuiltApproximator();
    }

    @Test
    public void listenerSnapshotTakenBeforeNestedRaceSerializationCannotRetainRetiredApproximation() throws Exception {
        final CountDownLatch listenersCaptured = new CountDownLatch(/* count */ 1);
        final CountDownLatch allowSerialization = new CountDownLatch(/* count */ 1);
        final AtomicBoolean firstSnapshot = new AtomicBoolean(/* initialValue */ true);
        final Future<byte[]> serializing = executor.submit(() -> {
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (final ObjectOutputStream output = new ObjectOutputStream(bytes) {
                {
                    enableReplaceObject(/* enable */ true);
                }
                @Override
                protected Object replaceObject(final Object object) throws IOException {
                    if (object instanceof Set<?> && ((Set<?>) object).stream().anyMatch(listener -> listener == race)
                            && firstSnapshot.getAndSet(false)) {
                        listenersCaptured.countDown();
                        await(allowSerialization);
                    }
                    return object;
                }
            }) {
                // The track listener snapshot is taken before serialization reaches the race through that snapshot.
                output.writeObject(race.getTrack(competitor));
                output.writeObject(race);
            }
            return bytes.toByteArray();
        });
        try {
            await(listenersCaptured);
            // Even protecting all of setStatus with the race serialization lock cannot retract this snapshot.
            final Field lockField = TrackedRaceWithWindEssentials.class.getDeclaredField("serializationLock");
            lockField.setAccessible(true);
            final NamedReentrantReadWriteLock serializationLock = (NamedReentrantReadWriteLock) lockField.get(race);
            LockUtil.lockForRead(serializationLock);
            try {
                setStatus(TrackedRaceStatusEnum.LOADING);
            } finally {
                LockUtil.unlockAfterRead(serializationLock);
            }
        } finally {
            allowSerialization.countDown();
        }
        final byte[] bytes = serializing.get(/* timeout */ 10, TimeUnit.SECONDS);
        try (final ObjectInputStream input = input(bytes)) {
            final Object restoredTrack = input.readObject();
            final DynamicTrackedRaceImpl copy = (DynamicTrackedRaceImpl) input.readObject();
            assertSame(restoredTrack, copy.getTrack(copy.getRace().getCompetitors().iterator().next()));
            assertEquals(/* expected */ 0,
                    countListeners(copy.getTrack(copy.getRace().getCompetitors().iterator().next()), CourseChangeBasedTrackApproximation.class));
            adopt(copy);
        }
        assertComponentCaches(/* suspended */ true);
        setStatus(TrackedRaceStatusEnum.TRACKING);
        assertRebuiltApproximator();
    }

    @Test
    public void standaloneApproximationRetainsItsSerializedListenerRelationship() throws Exception {
        final GPSFixTrack<Competitor, GPSFixMoving> track = race.getTrack(competitor);
        final CourseChangeBasedTrackApproximation standalone = new CourseChangeBasedTrackApproximation(track,
                competitor.getBoat().getBoatClass(), /* logFixes */ false);
        assertFalse(standalone.isTransient());
        final DynamicTrackedRaceImpl copy = copyRace();
        assertEquals(/* expected */ 1,
                countListeners(copy.getTrack(copy.getRace().getCompetitors().iterator().next()), CourseChangeBasedTrackApproximation.class));
        assertTrue(approximators(copy).isEmpty(), "Only the standalone listener should cross serialization");
    }

    private DynamicTrackedRaceImpl copyRace() throws Exception {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (final ObjectOutputStream output = new ObjectOutputStream(bytes)) {
            output.writeObject(race);
        }
        final DynamicTrackedRaceImpl result;
        try (final ObjectInputStream input = input(bytes.toByteArray())) {
            result = (DynamicTrackedRaceImpl) input.readObject();
        }
        return result;
    }

    private ObjectInputStream input(final byte[] bytes) throws IOException {
        return DomainFactory.INSTANCE.createObjectInputStreamResolvingAgainstThisFactory(new ByteArrayInputStream(bytes),
                /* listener */ null, /* classLoaderCache */ new HashMap<>());
    }

    private void adopt(final DynamicTrackedRaceImpl copy) {
        race = copy;
        competitor = (CompetitorWithBoat) race.getRace().getCompetitors().iterator().next();
        race.initializeAfterDeserialization();
    }

    private void assertComponentCaches(final boolean suspended) throws Exception {
        assertEquals(suspended, readBoolean(TrackedRaceImpl.class, race, "cachesSuspended"));
        assertTrackCaches(race.getTrack(competitor), suspended);
        for (final Mark mark : race.getMarks()) {
            assertTrackCaches(race.getOrCreateTrack(mark), suspended);
        }
    }

    private void assertTrackCaches(final GPSFixTrack<?, ?> track, final boolean suspended) throws Exception {
        assertEquals(suspended, readBoolean(GPSFixTrackImpl.class, track, "validityCachingSuspended"));
        assertEquals(suspended ? 0 : 1, countListeners(track, MaxSpeedCache.class),
                "Suspended tracks must not update max-speed caches; active tracks must have exactly one listener");
    }

    private void assertRebuiltApproximator() throws Exception {
        race.approximate(competitor, start, start.plus(/* milliseconds */ 600000));
        assertTrue(approximators(race).get(competitor).getNumberOfFixesAdded() > 0);
        assertEquals(/* expected */ 1,
                countListeners(race.getTrack(competitor), CourseChangeBasedTrackApproximation.class));
    }

    private int countListeners(final GPSFixTrack<?, ?> track, final Class<?> type) throws Exception {
        final Method method = GPSFixTrackImpl.class.getDeclaredMethod("getListeners");
        method.setAccessible(true);
        int result = 0;
        for (final Object listener : (Iterable<?>) method.invoke(track)) {
            if (type.isInstance(listener)) {
                result++;
            }
        }
        return result;
    }

    private boolean readBoolean(final Class<?> type, final Object instance, final String name) throws Exception {
        final Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.getBoolean(instance);
    }

    @SuppressWarnings("unchecked")
    private Map<Competitor, CourseChangeBasedTrackApproximation> approximators(final DynamicTrackedRaceImpl instance)
            throws Exception {
        final Field field = TrackedRaceImpl.class.getDeclaredField("maneuverApproximators");
        field.setAccessible(true);
        return (Map<Competitor, CourseChangeBasedTrackApproximation>) field.get(instance);
    }

    private void setStatus(final TrackedRaceStatusEnum status) {
        race.setStatus(new TrackedRaceStatusImpl(status, /* loadingProgress */ 0));
    }

    private static void await(final CountDownLatch latch) {
        try {
            assertTrue(latch.await(/* timeout */ 10, TimeUnit.SECONDS), "Controlled serialization phase not reached");
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    /** Pauses the source's first status-enum read; the restored status contains no test-thread dependencies. */
    public static class PausingLoadingStatus extends TrackedRaceStatusImpl {
        private static final long serialVersionUID = -713592428114677118L;
        private final transient Runnable beforeFirstRead;
        private final transient AtomicBoolean firstRead = new AtomicBoolean(/* initialValue */ true);

        public PausingLoadingStatus(final Runnable beforeFirstRead) {
            super(TrackedRaceStatusEnum.LOADING, /* loadingProgress */ 0);
            this.beforeFirstRead = beforeFirstRead;
        }

        @Override
        public TrackedRaceStatusEnum getStatus() {
            if (firstRead != null && firstRead.getAndSet(false)) {
                beforeFirstRead.run();
            }
            return super.getStatus();
        }
    }
}
