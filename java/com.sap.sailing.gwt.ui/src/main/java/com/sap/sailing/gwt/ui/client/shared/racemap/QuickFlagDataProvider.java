package com.sap.sailing.gwt.ui.client.shared.racemap;

import java.util.Map;

import com.sap.sailing.domain.common.dto.CompetitorDTO;
import com.sap.sailing.domain.common.dto.CompetitorWithBoatDTO;
import com.sap.sailing.domain.common.dto.LeaderboardDTO;
import com.sap.sailing.gwt.ui.client.LeaderboardUpdateListener;
import com.sap.sailing.gwt.ui.raceboard.RaceBoardPanel;
import com.sap.sailing.gwt.ui.shared.QuickRankDTO;
import com.sap.sailing.gwt.ui.shared.RaceMapDataDTO;
import com.sap.sailing.gwt.ui.shared.SpeedWithBearingDTO;

/**
 * The {@link QuickRankDTO} objects stored in the {@link RaceMap}'s {@code quickRanks} field may be obtained in
 * different ways. This interface abstracts the different strategies for how this may happen. If a {@link RaceMap} is
 * used in the context of a {@link RaceBoardPanel} which is a {@link LeaderboardUpdateListener}, {@link LeaderboardDTO}
 * objects can provide the up-to-date information for all aspects of the {@link QuickRankDTO} objects required.
 * Otherwise, the {@link QuickRankDTO} objects as received in the {@link RaceMapDataDTO} objects can be used. This may
 * not always be consistent and in sync with the leaderboard being shown for a particular time point because their
 * calculation in the back-end happens in a lower-priority thread, hence may be a bit delayed in a server under high
 * load. See also bug 4175.
 * The speedInKnots field values of {@link SpeedWithBearingDTO} objects are used to provide speed delivered from
 * server.
 * 
 * @author Axel Uhl (d043530)
 *
 */
public interface QuickFlagDataProvider {
    public interface QuickFlagDataListener {
        void rankChanged(String competitorIdAsString, QuickRankDTO oldQuickRank, QuickRankDTO quickRanks);

        void speedInKnotsChanged(CompetitorDTO competitor, Double quickSpeedInKnots);
    }

    void addQuickFlagDataListener(QuickFlagDataListener listener);

    void removeQuickFlagDataListener(QuickFlagDataListener listener);

    /**
     * When switching the underlying provider, this method allows to move current listeners to the new provider.
     * 
     * @param newProvider
     */
    public void moveListernersTo(QuickFlagDataProvider newProvider);

    /**
     * The strategy may or may not use this quick ranks information provided directly from the server. This information
     * may have been provided with some delay and may be slightly inconsistent with a {@link LeaderboardDTO leaderboard}
     * that was delivered through a different channel. Therefore, a strategy that has access to a current
     * {@link LeaderboardDTO leaderboard} should ignore this call if it already has quick ranks information available
     * from a leaderboard.
     * 
     * @param quickRanksFromServer
     *            keys are the competitor IDs as strings
     */
    void quickRanksReceivedFromServer(Map<String, QuickRankDTO> quickRanksFromServer);

    /**
     * Updates fallback speeds derived from server-provided GPS tracks. The map selects/interpolates fixes from
     * {@link FixesAndTails} for the displayed time, including when those fixes were already cached and no new
     * track data arrived. A strategy with an actively updating {@link LeaderboardDTO leaderboard} may prefer its
     * race-level speeds. When the leaderboard tab is closed and its updates stop, these fallback speeds keep
     * the competitor overlays updating with the tracks.
     * 
     * @param quickSpeedsFromServerInKnotsByCompetitorIdAsString
     *            keys are the {@link CompetitorDTO#getIdAsString() competitor IDs as string}, values are speeds
     *            at the displayed time in knots (nautical miles per hour); a null value clears an unavailable speed
     */
    void quickSpeedsInKnotsReceivedFromServer(Map<String, Double> quickSpeedsFromServerInKnotsByCompetitorIdAsString, Map<String, CompetitorDTO> competitorsByIdAsString);

    /**
     * @return keys are the {@link CompetitorWithBoatDTO#getIdAsString() competitor IDs are string}, values are the
     *         quick ranks pertaining to the competitors whose IDs are provided as keys
     */
    Map<String, QuickRankDTO> getQuickRanks();

    /**
     * @return the latest known speed over ground value for {@code competitor} in knots
     */
    Double getQuickSpeedsInKnots(CompetitorDTO competitor);
}
