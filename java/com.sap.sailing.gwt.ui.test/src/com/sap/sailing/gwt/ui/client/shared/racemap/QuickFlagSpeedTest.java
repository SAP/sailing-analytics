package com.sap.sailing.gwt.ui.client.shared.racemap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sap.sailing.domain.common.RegattaAndRaceIdentifier;
import com.sap.sailing.domain.common.RegattaNameAndRaceName;
import com.sap.sailing.domain.common.ScoringSchemeType;
import com.sap.sailing.domain.common.dto.CompetitorDTO;
import com.sap.sailing.domain.common.dto.CompetitorDTOImpl;
import com.sap.sailing.domain.common.dto.LeaderboardDTO;
import com.sap.sailing.domain.common.dto.LeaderboardEntryDTO;
import com.sap.sailing.domain.common.dto.LeaderboardRowDTO;
import com.sap.sailing.domain.common.dto.LegEntryDTO;
import com.sap.sailing.domain.common.dto.RaceColumnDTO;
import com.sap.sailing.gwt.ui.client.RaceCompetitorSelectionModel;
import com.sap.sailing.gwt.ui.client.shared.racemap.CompetitorInfoOverlays.DisplayedSpeed;
import com.sap.sailing.gwt.ui.client.shared.racemap.QuickFlagDataProvider.QuickFlagDataListener;
import com.sap.sailing.gwt.ui.raceboard.QuickFlagDataFromLeaderboardDTOProvider;
import com.sap.sailing.gwt.ui.shared.GPSFixDTOWithSpeedWindTackAndLegType;
import com.sap.sailing.gwt.ui.shared.QuickRankDTO;
import com.sap.sailing.gwt.ui.shared.SpeedWithBearingDTO;
import com.sap.sailing.gwt.ui.shared.WindDTO;
import com.sap.sse.common.impl.DegreeBearingImpl;
import com.sap.sse.common.impl.KnotSpeedWithBearingImpl;

/**
 * Checks the speed-source contract used by the selected-competitor overlays without requiring a browser.
 * Before the start, a race-level leaderboard speed can exist even without leg details or a ranking. Closing
 * the leaderboard tab must immediately select the map's GPS fallback, including when a leaderboard response
 * arrives late. Listener observations are checked alongside getters because existing overlays use notifications
 * while newly created overlays read the provider directly.
 */
public class QuickFlagSpeedTest {
    private static final String RACE_COLUMN = "R1";
    private final CompetitorDTO competitor = createCompetitor();
    private final RegattaAndRaceIdentifier race = new RegattaNameAndRaceName("Regatta", "Race");
    private final List<Double> notifications = new ArrayList<>();
    private final DisplayedSpeed displayedSpeed = new DisplayedSpeed();
    private GPSFixDTOWithSpeedWindTackAndLegType displayedFix;
    private int fallbackLookups;

    @Test
    public void preStartSpeedDoesNotRequireLegDetailsOrRanking() throws Exception {
        final QuickFlagDataFromLeaderboardDTOProvider provider = createProvider();
        final LeaderboardDTO leaderboard = leaderboard(/* speedInKnots */ 6.0, /* ranked */ false);
        provider.updateFlagData(leaderboard);
        assertSpeed(provider, /* expected */ 6.0);
        entry(leaderboard).currentSpeedAndCourseOverGround = speed(/* knots */ 8.0);
        provider.updateFlagData(leaderboard);
        assertSpeed(provider, /* expected */ 8.0);
    }

    @Test
    public void raceSpeedTakesPrecedenceOverLegSpeedAndGpsFallback() throws Exception {
        final QuickFlagDataFromLeaderboardDTOProvider provider = createProvider();
        updatePosition(/* knots */ 3.0);
        final LeaderboardDTO leaderboard = leaderboard(/* speedInKnots */ 7.0, /* ranked */ true);
        final LegEntryDTO leg = new LegEntryDTO();
        leg.started = true;
        leg.currentSpeedOverGroundInKnots = 15.0;
        entry(leaderboard).legDetails = Collections.singletonList(leg);
        provider.updateFlagData(leaderboard);
        updatePosition(/* knots */ 4.0);
        assertSpeed(provider, /* expected */ 7.0);
        leg.finished = true;
        entry(leaderboard).currentSpeedAndCourseOverGround = speed(/* knots */ 2.0);
        provider.updateFlagData(leaderboard);
        assertSpeed(provider, /* expected */ 2.0);
    }

    @Test
    public void rankedPreStartEntryWithEmptyLegDetailsStillProvidesSpeed() throws Exception {
        final QuickFlagDataFromLeaderboardDTOProvider provider = createProvider();
        final LeaderboardDTO leaderboard = leaderboard(/* speedInKnots */ 5.0, /* ranked */ true);
        entry(leaderboard).legDetails = Collections.emptyList();
        provider.updateFlagData(leaderboard);
        assertSpeed(provider, /* expected */ 5.0);
    }

    @Test
    public void hiddenLeaderboardUsesGpsAndRejectsLateLeaderboardSpeed() throws Exception {
        final QuickFlagDataFromLeaderboardDTOProvider provider = createProvider();
        final LeaderboardDTO leaderboard = leaderboard(/* speedInKnots */ 7.0, /* ranked */ false);
        provider.updateFlagData(leaderboard);
        updatePosition(/* knots */ 4.0);
        provider.setLeaderboardNotCurrentlyUpdating(true);
        assertSpeed(provider, /* expected */ 4.0);
        assertEquals(/* expected */ 4.0, notifications.get(notifications.size() - 1), /* delta */ 0.000001);
        updatePosition(/* knots */ 5.0);
        assertSpeed(provider, /* expected */ 5.0);
        provider.updateFlagData(leaderboard);
        assertSpeed(provider, /* expected */ 5.0);
        provider.setLeaderboardNotCurrentlyUpdating(false);
        assertSpeed(provider, /* expected */ 5.0);
        entry(leaderboard).currentSpeedAndCourseOverGround = speed(/* knots */ 9.0);
        provider.updateFlagData(leaderboard);
        assertSpeed(provider, /* expected */ 9.0);
    }

    @Test
    public void missingLeaderboardSpeedSelectsFallbackForGetterAndListener() throws Exception {
        final QuickFlagDataFromLeaderboardDTOProvider provider = createProvider();
        final LeaderboardDTO leaderboard = leaderboard(/* speedInKnots */ 7.0, /* ranked */ true);
        provider.updateFlagData(leaderboard);
        updatePosition(/* knots */ 4.0);
        entry(leaderboard).currentSpeedAndCourseOverGround = null;
        provider.updateFlagData(leaderboard);
        assertSpeed(provider, /* expected */ 4.0);
        assertEquals(/* expected */ 4.0, notifications.get(notifications.size() - 1), /* delta */ 0.000001);
        updatePosition(/* knots */ null);
        assertNull(provider.getQuickSpeedsInKnots(competitor, this::getFallbackSpeed));
        assertNull(displayedSpeed.getSpeedInKnots());
    }

    @Test
    public void switchingBackToUnrankedPreStartDataDiscardsOldLeaderboardSpeed() throws Exception {
        final QuickFlagDataFromLeaderboardDTOProvider provider = createProvider();
        provider.updateFlagData(leaderboard(/* speedInKnots */ 7.0, /* ranked */ true));
        updatePosition(/* knots */ 4.0);
        provider.updateFlagData(leaderboard(/* speedInKnots */ null, /* ranked */ false));
        assertSpeed(provider, /* expected */ 4.0);
    }

    @Test
    public void defaultProviderUsesDisplayedFixAndClearsMissingSpeed() {
        final DefaultQuickFlagDataProvider provider = new DefaultQuickFlagDataProvider();
        listen(provider);
        updatePosition(/* knots */ 3.0);
        assertSpeed(provider, /* expected */ 3.0);
        updatePosition(/* knots */ 5.0);
        assertSpeed(provider, /* expected */ 5.0);
        updatePosition(/* knots */ null);
        assertNull(provider.getQuickSpeedsInKnots(competitor, this::getFallbackSpeed));
        assertNull(displayedSpeed.getSpeedInKnots());
    }

    @Test
    public void leaderboardSpeedNeverEvaluatesFallback() throws Exception {
        final QuickFlagDataFromLeaderboardDTOProvider provider = createProvider();
        provider.updateFlagData(leaderboard(/* speedInKnots */ 7.0, /* ranked */ false));
        updatePosition(/* knots */ 4.0);
        assertSpeed(provider, /* expected */ 7.0);
        updatePosition(/* knots */ 5.0);
        assertSpeed(provider, /* expected */ 7.0);
        assertEquals(/* expected */ 0, fallbackLookups);
    }

    @Test
    public void pausedSourceSwitchUsesLastDisplayedFixWithoutFallbackLookup() throws Exception {
        final QuickFlagDataFromLeaderboardDTOProvider provider = createProvider();
        final LeaderboardDTO leaderboard = leaderboard(/* speedInKnots */ 7.0, /* ranked */ false);
        provider.updateFlagData(leaderboard);
        updatePosition(/* knots */ 4.0);
        // Replay stops here: neither another position update nor a fallback getter is needed to change the label.
        provider.setLeaderboardNotCurrentlyUpdating(true);
        assertEquals(/* expected */ 4.0, displayedSpeed.getSpeedInKnots(), /* delta */ 0.000001);
        assertEquals(/* expected */ 4.0, notifications.get(notifications.size() - 1), /* delta */ 0.000001);
        provider.updateFlagData(leaderboard);
        assertEquals(/* expected */ 4.0, displayedSpeed.getSpeedInKnots(), /* delta */ 0.000001);
        provider.setLeaderboardNotCurrentlyUpdating(false);
        provider.updateFlagData(leaderboard);
        assertEquals(/* expected */ 7.0, displayedSpeed.getSpeedInKnots(), /* delta */ 0.000001);
        assertEquals(/* expected */ 0, fallbackLookups);
    }

    @Test
    public void missingSpeedEvaluatesFallbackOnlyWhenRequested() throws Exception {
        final QuickFlagDataFromLeaderboardDTOProvider provider = createProvider();
        provider.updateFlagData(leaderboard(/* speedInKnots */ null, /* ranked */ false));
        updatePosition(/* knots */ 4.0);
        assertEquals(/* expected */ 0, fallbackLookups);
        assertSpeed(provider, /* expected */ 4.0);
        assertEquals(/* expected */ 1, fallbackLookups);
    }

    @Test
    public void newlyCreatedOverlayUsesItsPositionFixUntilLeaderboardSpeedArrives() {
        updatePosition(/* knots */ 4.0);
        final DisplayedSpeed newlyCreated = new DisplayedSpeed();
        newlyCreated.setPreferredSpeedInKnots(new DefaultQuickFlagDataProvider().getQuickSpeedsInKnots(competitor));
        newlyCreated.setPositionFix(displayedFix);
        assertEquals(/* expected */ 4.0, newlyCreated.getSpeedInKnots(), /* delta */ 0.000001);
        newlyCreated.setPreferredSpeedInKnots(/* preferredSpeedInKnots */ 7.0);
        assertEquals(/* expected */ 7.0, newlyCreated.getSpeedInKnots(), /* delta */ 0.000001);
        newlyCreated.setPreferredSpeedInKnots(/* preferredSpeedInKnots */ null);
        assertEquals(/* expected */ 4.0, newlyCreated.getSpeedInKnots(), /* delta */ 0.000001);
    }

    private QuickFlagDataFromLeaderboardDTOProvider createProvider() throws Exception {
        final RaceCompetitorSelectionModel selection = new RaceCompetitorSelectionModel(/* hasMultiSelection */ true,
                /* competitorColorProvider */ null, Collections.emptyMap());
        selection.addAll(Collections.singletonList(competitor));
        final RaceCompetitorSet competitors = new RaceCompetitorSet(selection);
        competitors.setIdsAsStringsOfCompetitorsInRace(Collections.singleton(competitor.getIdAsString()));
        final QuickFlagDataFromLeaderboardDTOProvider result = new QuickFlagDataFromLeaderboardDTOProvider(competitors, race);
        listen(result);
        return result;
    }

    private void listen(final QuickFlagDataProvider provider) {
        provider.addQuickFlagDataListener(new QuickFlagDataListener() {
            @Override
            public void rankChanged(final String competitorIdAsString, final QuickRankDTO oldQuickRank, final QuickRankDTO quickRanks) {
            }

            @Override
            public void speedInKnotsChanged(final CompetitorDTO updatedCompetitor, final Double quickSpeedInKnots) {
                assertEquals(competitor.getIdAsString(), updatedCompetitor.getIdAsString());
                displayedSpeed.setPreferredSpeedInKnots(quickSpeedInKnots);
                notifications.add(displayedSpeed.getSpeedInKnots());
            }
        });
    }

    private void updatePosition(final Double knots) {
        displayedFix = new GPSFixDTOWithSpeedWindTackAndLegType(new Date(/* date */ 1000), /* position */ null,
                knots == null ? null : new SpeedWithBearingDTO(knots, /* bearingInDegrees */ 90),
                /* optionalTrueHeading */ null, /* wind */ (WindDTO) null, /* tack */ null,
                /* legType */ null, /* extrapolated */ false);
        displayedSpeed.setPositionFix(displayedFix);
    }

    private Double getFallbackSpeed() {
        fallbackLookups++;
        return displayedFix == null || displayedFix.speedWithBearing == null ? null : displayedFix.speedWithBearing.speedInKnots;
    }

    private void assertSpeed(final QuickFlagDataProvider provider, final double expected) {
        assertEquals(expected, provider.getQuickSpeedsInKnots(competitor, this::getFallbackSpeed), /* delta */ 0.000001);
        assertEquals(expected, displayedSpeed.getSpeedInKnots(), /* delta */ 0.000001);
    }

    private LeaderboardDTO leaderboard(final Double speedInKnots, final boolean ranked) {
        final LeaderboardDTO result = new LeaderboardDTO("Regatta", new Date(/* date */ 1000),
                /* timePointOfLastCorrectionsValidity */ null, /* comment */ null, ScoringSchemeType.LOW_POINT,
                /* higherScoreIsBetter */ false, () -> "leaderboard", /* hasOverallDetails */ false, /* boatClass */ null);
        final RaceColumnDTO column = new RaceColumnDTO(RACE_COLUMN, /* oneAlwaysStaysOne */ false);
        column.setRaceIdentifier(/* fleet */ null, race);
        result.setRaceList(Collections.singletonList(column));
        result.competitors = Collections.singletonList(competitor);
        result.setCompetitorsFromBestToWorst(RACE_COLUMN, ranked ? Collections.singletonList(competitor) : Collections.emptyList());
        final LeaderboardRowDTO row = new LeaderboardRowDTO();
        row.competitor = competitor;
        row.fieldsByRaceColumnName = new HashMap<>();
        final LeaderboardEntryDTO entry = new LeaderboardEntryDTO();
        entry.race = race;
        entry.currentSpeedAndCourseOverGround = speedInKnots == null ? null : speed(speedInKnots);
        row.fieldsByRaceColumnName.put(RACE_COLUMN, entry);
        result.rows = Collections.singletonMap(competitor, row);
        return result;
    }

    private LeaderboardEntryDTO entry(final LeaderboardDTO leaderboard) {
        return leaderboard.rows.get(competitor).fieldsByRaceColumnName.get(RACE_COLUMN);
    }

    private KnotSpeedWithBearingImpl speed(final double knots) {
        return new KnotSpeedWithBearingImpl(knots, new DegreeBearingImpl(/* degrees */ 90));
    }

    static CompetitorDTO createCompetitor() {
        return new CompetitorDTOImpl("Competitor", "C", /* color */ null, /* email */ null,
                /* twoLetterIsoCountryCode */ null, /* threeLetterIocCountryCode */ null, /* countryName */ null,
                "competitor", /* imageURL */ null, /* flagImageURL */ null, /* timeOnTimeFactor */ null,
                /* timeOnDistanceAllowancePerNauticalMile */ null, /* searchTag */ null);
    }
}
