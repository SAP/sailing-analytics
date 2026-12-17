package com.sap.sailing.server.gateway.test.support;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

import com.sap.sailing.domain.abstractlog.impl.LogEventAuthorImpl;
import com.sap.sailing.domain.abstractlog.regatta.events.impl.RegattaLogRegisterCompetitorEventImpl;
import com.sap.sailing.domain.base.BoatClass;
import com.sap.sailing.domain.base.Regatta;
import com.sap.sailing.domain.base.Series;
import com.sap.sailing.domain.base.impl.BoatClassImpl;
import com.sap.sailing.domain.base.impl.BoatImpl;
import com.sap.sailing.domain.base.impl.CompetitorWithBoatImpl;
import com.sap.sailing.domain.base.impl.DynamicCompetitor;
import com.sap.sailing.domain.base.impl.FleetImpl;
import com.sap.sailing.domain.base.impl.RegattaImpl;
import com.sap.sailing.domain.base.impl.SeriesImpl;
import com.sap.sailing.domain.base.impl.TeamImpl;
import com.sap.sailing.domain.common.CompetitorRegistrationType;
import com.sap.sailing.domain.common.MaxPointsReason;
import com.sap.sailing.domain.common.ScoringSchemeType;
import com.sap.sailing.domain.leaderboard.RegattaLeaderboard;
import com.sap.sailing.domain.leaderboard.impl.RegattaLeaderboardImpl;
import com.sap.sailing.domain.leaderboard.impl.ThresholdBasedResultDiscardingRuleImpl;
import com.sap.sailing.domain.ranking.OneDesignRankingMetric;
import com.sap.sailing.server.interfaces.RacingEventService;
import com.sap.sse.common.impl.MillisecondsTimePoint;
import com.sap.sse.mongodb.MongoDBService;

/**
 * Supplies the local data for the Selenium result-import regression. A POST creates a leaderboard with an ordinary
 * race, a factor-two "one stays one" race and a double-points medal race. Explicit score corrections provide results
 * without tracking any external races. The worst non-medal result is discarded; the accompanying XRR document has
 * both matching results and deliberate differences in points and reasons, including discarded results.
 * <p>
 * {@link ScoreCorrectionFixtureProvider} supplies the fixed official-results document to the real XRR importer.
 * Only the test-support web application exposes this servlet, and fixture creation requires the same
 * {@code winddbTest} database as {@link ClearStateServlet}.
 */
public class ScoreCorrectionFixtureServlet extends HttpServlet {
    private static final long serialVersionUID = -7504283726059441356L;
    private static final String LEADERBOARD_NAME = "ScoreCorrectionImportTest";

    @Override
    protected void doPost(final HttpServletRequest request, final HttpServletResponse response) throws IOException {
        if (!"winddbTest".equals(MongoDBService.INSTANCE.getConfiguration().getDatabaseName())) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "Score correction fixtures require winddbTest");
        } else {
            final BundleContext context = (BundleContext) getServletContext().getAttribute("osgi-bundlecontext");
            final ServiceReference<RacingEventService> reference = context.getServiceReference(RacingEventService.class);
            final RacingEventService service = reference == null ? null : context.getService(reference);
            if (service == null) {
                response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Racing event service unavailable");
            } else {
                try {
                    if (service.getLeaderboardByName(LEADERBOARD_NAME) != null) {
                        response.sendError(HttpServletResponse.SC_CONFLICT, "Clear test state before installing fixture");
                    } else {
                        createLeaderboard(service);
                        response.setStatus(HttpServletResponse.SC_NO_CONTENT);
                    }
                } finally {
                    context.ungetService(reference);
                }
            }
        }
    }

    private void createLeaderboard(final RacingEventService service) {
        final BoatClass boatClass = new BoatClassImpl("Laser", /* typicallyStartsUpwind */ true);
        final Series ordinary = series("Opening", "R1", /* medal */ false);
        final Series slalom = series("Slalom", "R2", /* medal */ false);
        slalom.setOneAlwaysStaysOne(true);
        slalom.getRaceColumnByName("R2").setFactor(/* factor */ 2.0);
        final Series medal = series("Medal", "M", /* medal */ true);
        final Regatta regatta = new RegattaImpl(LEADERBOARD_NAME, boatClass,
                /* canBoatsOfCompetitorsChangePerRace */ false, CompetitorRegistrationType.CLOSED,
                /* startDate */ null, /* endDate */ null, Arrays.asList(ordinary, slalom, medal), /* persistent */ false,
                service.getBaseDomainFactory().createScoringScheme(ScoringSchemeType.LOW_POINT), UUID.randomUUID(),
                /* courseArea */ null, OneDesignRankingMetric::new, /* registrationLinkSecret */ null);
        final RegattaLeaderboard leaderboard = new RegattaLeaderboardImpl(regatta,
                new ThresholdBasedResultDiscardingRuleImpl(new int[] { 2 }));
        addCompetitor(service, leaderboard, boatClass, "GER 1", /* ordinaryPoints */ 1, /* slalomPoints */ 15,
                MaxPointsReason.DNF);
        addCompetitor(service, leaderboard, boatClass, "GER 2", /* ordinaryPoints */ 1, /* slalomPoints */ 13,
                MaxPointsReason.NONE);
        addCompetitor(service, leaderboard, boatClass, "GER 3", /* ordinaryPoints */ 1, /* slalomPoints */ 15,
                MaxPointsReason.DNF);
        addCompetitor(service, leaderboard, boatClass, "GER 4", /* ordinaryPoints */ 5, /* slalomPoints */ 1,
                MaxPointsReason.NONE);
        addCompetitor(service, leaderboard, boatClass, "GER 5", /* ordinaryPoints */ 22, /* slalomPoints */ 1,
                MaxPointsReason.NONE);
        service.addLeaderboard(leaderboard);
    }

    private Series series(final String name, final String race, final boolean medal) {
        return new SeriesImpl(name, medal, /* isFleetsCanRunInParallel */ true,
                Collections.singleton(new FleetImpl("Default")), Collections.singleton(race),
                /* trackedRegattaRegistry */ null);
    }

    private void addCompetitor(final RacingEventService service, final RegattaLeaderboard leaderboard, final BoatClass boatClass,
            final String sailId, final double ordinaryPoints, final double slalomPoints, final MaxPointsReason reason) {
        final DynamicCompetitor competitor = new CompetitorWithBoatImpl(UUID.randomUUID(), sailId, sailId,
                /* color */ null, /* email */ null, /* flagImage */ null,
                new TeamImpl(sailId, Collections.emptyList(), /* coach */ null), /* timeOnTimeFactor */ null,
                /* timeOnDistanceAllowancePerNauticalMile */ null, /* searchTag */ null,
                new BoatImpl(UUID.randomUUID(), sailId, boatClass, sailId));
        service.getCompetitorAndBoatStore().addNewCompetitors(Collections.singleton(competitor));
        leaderboard.getRegatta().getRegattaLog().add(new RegattaLogRegisterCompetitorEventImpl(MillisecondsTimePoint.now(),
                MillisecondsTimePoint.now(), new LogEventAuthorImpl("Score correction fixture", /* priority */ 0),
                UUID.randomUUID(), competitor));
        leaderboard.getScoreCorrection().correctScore(competitor, leaderboard.getRaceColumnByName("R1"), ordinaryPoints);
        leaderboard.getScoreCorrection().correctScore(competitor, leaderboard.getRaceColumnByName("R2"), slalomPoints);
        leaderboard.getScoreCorrection().setMaxPointsReason(competitor, leaderboard.getRaceColumnByName("R2"), reason);
        leaderboard.getScoreCorrection().correctScore(competitor, leaderboard.getRaceColumnByName("M"), /* correctedScore */ 5.0);
    }
}
