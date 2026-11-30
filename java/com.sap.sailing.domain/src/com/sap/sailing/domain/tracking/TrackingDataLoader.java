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
     */
    default void waitForPendingJobs() throws InterruptedException {
    }
}
