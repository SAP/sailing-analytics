package com.sap.sailing.gwt.ui.raceboard;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;

import com.sap.sailing.domain.common.RaceIdentifier;
import com.sap.sailing.domain.common.dto.CompetitorDTO;
import com.sap.sailing.domain.common.dto.LeaderboardDTO;
import com.sap.sailing.domain.common.dto.LeaderboardEntryDTO;
import com.sap.sailing.domain.common.dto.LeaderboardRowDTO;
import com.sap.sailing.domain.common.dto.LegEntryDTO;
import com.sap.sailing.domain.common.dto.RaceColumnDTO;
import com.sap.sailing.gwt.ui.client.shared.racemap.RaceCompetitorSet;
import com.sap.sailing.gwt.ui.shared.QuickRankDTO;
import com.sap.sse.common.Util;

/**
 * Computes flag data maps based on data coming from Leaderboard or delivered asynchronously from server. For Ranks
 * computes a map of {@link QuickRankDTO}s from a {@link LeaderboardDTO} and a {@link RaceCompetitorSet}, restricting
 * the calculation to those competitors actually taking part in a race. If the {@link LeaderboardDTO} does not contain
 * detail information about the race, only the order "from best to worst" is used, and ranks are determined based on it,
 * whereas the {@link QuickRankDTO#legNumberOneBased leg numbers} will continue to be accepted from the quick ranks
 * coming from the server.
 * <p>
 * 
 * Speed over ground is taken from {@link LeaderboardEntryDTO#currentSpeedAndCourseOverGround}, independently of
 * leg details or ranks. This also supplies speed before the start and after the finish. If the leaderboard does
 * not provide a speed, the fallback supplied through {@link #quickSpeedsInKnotsReceivedFromServer(Map, Map)} is
 * used. The map derives that fallback from its cached GPS fixes for the displayed time point, rather than from
 * the last fix in a newly received track segment, which may describe a different time.
 * <p>
 * 
 * Closing the leaderboard tab suppresses leaderboard updates, while the map continues to update its tracks.
 * {@link #setLeaderboardNotCurrentlyUpdating(boolean)} switches to the GPS fallback and discards leaderboard
 * speeds. Reopening the tab keeps using the fallback until another leaderboard update supplies a speed.
 * A leaderboard response arriving after the tab was closed must not restore the discarded speeds.
 * 
 * @author Axel Uhl (d043530)
 *
 */
public class QuickFlagDataFromLeaderboardDTOProvider extends AbstractQuickFlagDataProvider {
    private final Map<String, QuickRankDTO> quickRanks = new HashMap<>();
    
    /**
     * Speeds derived from the map's cached fixes for the displayed time, used when leaderboard speed is unavailable.
     */
    private final Map<String, Double> quickSpeedsInKnots = new HashMap<>();
    
    /**
     * Non-null race-level leaderboard speeds, cleared when leaderboard updates stop. While updates are active,
     * these values take precedence over {@link #quickSpeedsInKnots}.
     */
    private final Map<String, Double> speedsFromLeaderboardInKnots = new HashMap<>();
    
    private final RaceCompetitorSet raceCompetitorSet;
    private final RaceIdentifier selectedRace;
    private boolean lastLeaderboardProvidedLegNumbers;
    private String raceColumnName;
    private boolean leaderboardNotCurrentlyUpdating;

    public QuickFlagDataFromLeaderboardDTOProvider(RaceCompetitorSet raceCompetitorSet, RaceIdentifier selectedRace) {
        this.raceCompetitorSet = raceCompetitorSet;
        this.selectedRace = selectedRace;
    }

    public void setLeaderboardNotCurrentlyUpdating(final boolean leaderboardNotCurrentlyUpdating) {
        this.leaderboardNotCurrentlyUpdating = leaderboardNotCurrentlyUpdating;
        if (leaderboardNotCurrentlyUpdating) {
            speedsFromLeaderboardInKnots.clear();
            final Iterable<CompetitorDTO> competitors = raceCompetitorSet.getCompetitorsParticipatingInRace();
            if (competitors != null) {
                for (final CompetitorDTO competitor : competitors) {
                    notifyListenersSpeedInKnotsChanged(competitor, getQuickSpeedsInKnots(competitor));
                }
            }
        }
    }

    @Override
    public void quickRanksReceivedFromServer(Map<String, QuickRankDTO> quickRanksFromServer) {
        if (quickRanks.isEmpty() || leaderboardNotCurrentlyUpdating) {
            for (final Entry<String, QuickRankDTO> e : quickRanksFromServer.entrySet()) {
                final QuickRankDTO oldQuickRank = quickRanks.put(e.getKey(), e.getValue());
                notifyListenersRankChanged(e.getKey(), oldQuickRank, e.getValue());
            }
        } else if (!lastLeaderboardProvidedLegNumbers) {
            // extract at least the leg numbers and update existing quick ranks accordingly in place
            for (final Entry<String, QuickRankDTO> e : quickRanks.entrySet()) {
                final QuickRankDTO quickRankFromServer = quickRanksFromServer.get(e.getKey());
                if (quickRankFromServer != null) {
                    e.getValue().legNumberOneBased = quickRankFromServer.legNumberOneBased;
                }
            }
        }
    }

    public void updateFlagData(final LeaderboardDTO leaderboard) {
        determineRaceColumnName(leaderboard);
        updateSpeedsFromLeaderboard(leaderboard);
        if (raceColumnName != null) {
            final List<CompetitorDTO> competitorsFromBestToWorst = leaderboard
                    .getCompetitorsFromBestToWorst(raceColumnName);
            if (competitorsFromBestToWorst.isEmpty()) {
                for (CompetitorDTO c : leaderboard.competitors) {
                    final QuickRankDTO quickRank = new QuickRankDTO(c, /* oneBasedRank */ 0,
                            /* leg number ignored */ 0);
                    QuickRankDTO oldQuickRank = quickRanks.put(c.getIdAsString(), quickRank);
                    if (!Util.equalsWithNull(oldQuickRank, quickRank)) {
                        notifyListenersRankChanged(c.getIdAsString(), oldQuickRank, quickRank);
                    }
                }
            } else {
                int oneBasedRank = 1;
                for (final CompetitorDTO c : competitorsFromBestToWorst) {
                    if (Util.contains(raceCompetitorSet.getIdsOfCompetitorsParticipatingInRaceAsStrings(),
                            c.getIdAsString())) {
                        final LeaderboardRowDTO row = leaderboard.rows.get(c);
                        final int oneBasedLegNumber;
                        if (row != null && row.fieldsByRaceColumnName.get(raceColumnName) != null) {
                            final LeaderboardEntryDTO raceEntryForCompetitor = row.fieldsByRaceColumnName
                                    .get(raceColumnName);
                            List<LegEntryDTO> legDetailsList = raceEntryForCompetitor.legDetails;
                            if (raceEntryForCompetitor != null && legDetailsList != null) {
                                final int oneBasedLegNumberCandidate = raceEntryForCompetitor.getOneBasedCurrentLegNumber();
                                if (oneBasedLegNumberCandidate > 0 && oneBasedLegNumberCandidate == legDetailsList.size()
                                        && legDetailsList.get(oneBasedLegNumberCandidate-1).finished) {
                                    oneBasedLegNumber = 0;
                                } else {
                                    oneBasedLegNumber = oneBasedLegNumberCandidate;
                                }
                                lastLeaderboardProvidedLegNumbers = true;
                            } else {
                                oneBasedLegNumber = 0;
                                lastLeaderboardProvidedLegNumbers = false;
                            }
                        } else {
                            oneBasedLegNumber = 0;
                        }
                        QuickRankDTO quickRankToUpdate = quickRanks.get(c.getIdAsString());
                        if (quickRankToUpdate == null) {
                            final QuickRankDTO quickRankDTO = new QuickRankDTO(c, oneBasedRank, oneBasedLegNumber);
                            quickRanks.put(c.getIdAsString(), quickRankDTO);
                            notifyListenersRankChanged(c.getIdAsString(), /* oldQuickRank */ null, quickRankDTO);
                        } else {
                            final QuickRankDTO oldQuickRank = new QuickRankDTO(quickRankToUpdate.competitor,
                                    quickRankToUpdate.oneBasedRank, quickRankToUpdate.legNumberOneBased);
                            quickRankToUpdate.oneBasedRank = oneBasedRank;
                            if (lastLeaderboardProvidedLegNumbers) {
                                quickRankToUpdate.legNumberOneBased = oneBasedLegNumber;
                            }
                            notifyListenersRankChanged(c.getIdAsString(), oldQuickRank, quickRankToUpdate);
                        }
                        oneBasedRank++;
                    }
                }
            }
        }
    }

    private void updateSpeedsFromLeaderboard(final LeaderboardDTO leaderboard) {
        if (!leaderboardNotCurrentlyUpdating) {
            speedsFromLeaderboardInKnots.clear();
            for (final CompetitorDTO competitor : leaderboard.competitors) {
                if (raceCompetitorSet.getIdsOfCompetitorsParticipatingInRaceAsStrings() == null
                        || Util.contains(raceCompetitorSet.getIdsOfCompetitorsParticipatingInRaceAsStrings(), competitor.getIdAsString())) {
                    final LeaderboardRowDTO row = leaderboard.rows.get(competitor);
                    final LeaderboardEntryDTO raceEntry = row == null ? null : row.fieldsByRaceColumnName.get(raceColumnName);
                    if (raceEntry != null && raceEntry.currentSpeedAndCourseOverGround != null) {
                        speedsFromLeaderboardInKnots.put(competitor.getIdAsString(), raceEntry.currentSpeedAndCourseOverGround.getKnots());
                    }
                    // Also notify when leaderboard speed disappears, so an existing overlay switches to the fallback.
                    notifyListenersSpeedInKnotsChanged(competitor, getQuickSpeedsInKnots(competitor));
                }
            }
        }
    }

    @Override
    public Map<String, QuickRankDTO> getQuickRanks() {
        return quickRanks;
    }

    private void determineRaceColumnName(final LeaderboardDTO leaderboard) {
        RaceColumnDTO raceColumn = leaderboard.getRaceColumnByName(raceColumnName);
        if (raceColumn == null || !raceColumn.containsRace(selectedRace)) {
            raceColumnName = getRaceColumnName(leaderboard, selectedRace);
        }
    }

    @Override
    public void quickSpeedsInKnotsReceivedFromServer(Map<String, Double> quickSpeedsFromServerInKnotsByCompetitorIdAsString, Map<String, CompetitorDTO> competitorsByIdAsString) {
        for (final Entry<String, Double> e : quickSpeedsFromServerInKnotsByCompetitorIdAsString.entrySet()) {
            quickSpeedsInKnots.put(e.getKey(), e.getValue());
            // pass the quick speed info on in case we have no speed info from the leaderboard
            if (speedsFromLeaderboardInKnots.get(e.getKey()) == null || leaderboardNotCurrentlyUpdating) {
                notifyListenersSpeedInKnotsChanged(competitorsByIdAsString.get(e.getKey()), e.getValue());
            }
        }
    }

    @Override
    public Double getQuickSpeedsInKnots(final CompetitorDTO competitor) {
        final Double result;
        final Double leaderboardSpeed = speedsFromLeaderboardInKnots.get(competitor.getIdAsString());
        if (leaderboardSpeed != null && !leaderboardNotCurrentlyUpdating) {
            result = leaderboardSpeed;
        } else {
            result = quickSpeedsInKnots.get(competitor.getIdAsString());
        }
        return result;
    }

    private String getRaceColumnName(LeaderboardDTO leaderboard, RaceIdentifier selectedRace) {
        for (final RaceColumnDTO raceColumn : leaderboard.getRaceList()) {
            if (raceColumn.containsRace(selectedRace)) {
                return raceColumn.getName();
            }
        }
        return null;
    }
}
