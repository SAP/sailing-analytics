package com.sap.sailing.server.masterdata;

import java.util.HashSet;
import java.util.Set;

import com.sap.sailing.domain.base.Fleet;
import com.sap.sailing.domain.base.RaceColumn;
import com.sap.sailing.domain.common.RaceIdentifier;
import com.sap.sailing.domain.common.RegattaNameAndRaceName;
import com.sap.sailing.domain.leaderboard.Leaderboard;
import com.sap.sailing.domain.leaderboard.LeaderboardGroup;
import com.sap.sailing.domain.masterdataimport.TopLevelMasterData;
import com.sap.sailing.domain.tracking.DynamicTrackedRace;
import com.sap.sailing.server.interfaces.RacingEventService;

/**
 * Suspends caches of already-loaded destination races referenced by {@link TopLevelMasterData#getLeaderboardGroups()}
 * while {@link MasterDataImporter#importFromStream(java.io.InputStream, java.util.UUID, boolean)} stores streamed fixes.
 * This primarily protects repeated imports: storing fixes synchronously notifies those races' sensor-store listeners,
 * so their existing directional track-fix approximators must be detached before the bulk updates arrive.
 * <p>
 * The scope is acquired before {@link com.sap.sailing.server.operationaltransformation.ImportMasterDataOperation}
 * creates or starts the imported races. If none of the referenced races is already loaded, this scope is empty.
 * Newly created races instead use ordinary {@link com.sap.sailing.domain.common.TrackedRaceStatusEnum#LOADING}
 * cache suspension while subsequently loading the imported fixes from storage; they do not require this scope.
 * <p>
 * Each existing target race acquires one process-local suspension through
 * {@link DynamicTrackedRace#suspendAllCachesNotUpdatingWhileLoading()}, in addition to any suspension owned by ordinary
 * race loading or another import. {@link #close()} releases only this scope's acquisition through
 * {@link DynamicTrackedRace#resumeAllCachesNotUpdatingWhileLoading()}. These acquisitions and releases are not replicated;
 * a replica reconstructs its loading suspension from the serialized race and subsequent replicated status transitions.
 */
class MasterDataImportCacheSuspension implements AutoCloseable {
    private final Set<DynamicTrackedRace> suspendedRaces = new HashSet<>();

    MasterDataImportCacheSuspension(final TopLevelMasterData masterData, final RacingEventService service) {
        try {
            for (final LeaderboardGroup group : masterData.getLeaderboardGroups()) {
                for (final Leaderboard leaderboard : group.getLeaderboards()) {
                    for (final RaceColumn column : leaderboard.getRaceColumns()) {
                        for (final Fleet fleet : column.getFleets()) {
                            final RaceIdentifier identifier = column.getRaceIdentifier(fleet);
                            final DynamicTrackedRace race = identifier == null ? null : service.getTrackedRace(
                                    new RegattaNameAndRaceName(identifier.getRegattaName(), identifier.getRaceName()));
                            if (race != null && !suspendedRaces.contains(race)) {
                                race.suspendAllCachesNotUpdatingWhileLoading();
                                suspendedRaces.add(race);
                            }
                        }
                    }
                }
            }
        } catch (final RuntimeException | Error failure) {
            try {
                close();
            } catch (final RuntimeException | Error cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    @Override
    public void close() {
        RuntimeException failure = null;
        for (final DynamicTrackedRace race : suspendedRaces) {
            try {
                race.resumeAllCachesNotUpdatingWhileLoading();
            } catch (final RuntimeException e) {
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        suspendedRaces.clear();
        if (failure != null) {
            throw failure;
        }
    }
}
