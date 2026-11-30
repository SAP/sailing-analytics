package com.sap.sailing.domain.tracking;

/**
 * Classes that load data for a {@link TrackedRace} and therefore contribute to the composite
 * status of a tracked race. A {@link TrackingDataLoader} must update its state in the associated {@link TrackedRace}
 * by calling {@link DynamicTrackedRace#onStatusChanged(TrackingDataLoader, TrackedRaceStatus)} with a self-reference
 * and the actual status.
 */
public interface TrackingDataLoader {
    /**
     * Waits for jobs and status updates already admitted by an asynchronous loader. Called without holding
     * race status or loader-registration locks. Synchronous publishers need no additional wait.
     * Must not be called from a loader job, a status publisher, or any callback synchronously invoked by them:
     * such a call can wait for its own execution to finish. The calling-context restrictions of
     * {@link TrackedRace#waitForLoadingToFinish()} also apply when calling this method directly.
     *
     * @throws AssertionError
     *             if assertions are enabled and the implementation detects an unsafe calling context
     */
    default void waitForPendingJobs() throws InterruptedException {
    }
}
