package com.sap.sse.landscape.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import com.sap.sse.common.TimePoint;
import com.sap.sse.common.Util;
import com.sap.sse.common.Util.Pair;
import com.sap.sse.landscape.Release;
import com.sap.sse.landscape.impl.GithubReleasesRepository.ReleasesPage;
import com.sap.sse.util.ThreadPoolUtil;

public class TestGithubReleaseRepository {
    private static final String DOCKER_25 = "docker-25";
    private static final String MAIN = "main";
    /**
     * Owner of {@link #REPOSITORY_WITH_MORE_THAN_THOUSAND_RELEASES_NAME}, a public repository with well over the 1000
     * releases the REST API serves; used to verify that all releases can be enumerated.
     */
    private static final String REPOSITORY_WITH_MORE_THAN_THOUSAND_RELEASES_OWNER = "SAP";
    private static final String REPOSITORY_WITH_MORE_THAN_THOUSAND_RELEASES_NAME = "sailing-analytics";
    private static final String OLD_DOCKER_17_RELEASE_NAME = "docker-17-202404262046";
    private static GithubReleasesRepository repository;
    
    @BeforeAll
    public static void setUp() {
        repository = new GithubReleasesRepository("SAP", "sailing-analytics", MAIN);
    }
    
    @Test
    public void testAtLeastOneRelease() {
        assertFalse(Util.isEmpty(repository));
    }
    
    @Test
    public void testAtLeastOneMainRelease() {
        final Release latestMasterRelease = repository.getLatestDefaultRelease();
        assertNotNull(latestMasterRelease);
        assertEquals(MAIN, latestMasterRelease.getBaseName());
    }

    @Test
    public void testAtLeastOneDocker25Release() {
        final Release latestDocker25Release = repository.getLatestRelease(DOCKER_25);
        assertNotNull(latestDocker25Release);
        assertEquals(DOCKER_25, latestDocker25Release.getBaseName());
    }
    
    @Test
    public void testLinkToNextPageFromFirst() {
        assertEquals("https://api.github.com/repositories/790295432/releases?page=2",
                repository.getNextPageURL("<https://api.github.com/repositories/790295432/releases?page=2>; rel=\"next\", <https://api.github.com/repositories/790295432/releases?page=27>; rel=\"last\""));
    }

    @Test
    public void testLinkToNextPageFromMiddleWith100PerPage() {
        assertEquals("https://api.github.com/repositories/790295432/releases?per_page=100&page=5",
                repository.getNextPageURL("<https://api.github.com/repositories/790295432/releases?per_page=100&page=3>; rel=\"prev\", <https://api.github.com/repositories/790295432/releases?per_page=100&page=5>; rel=\"next\", <https://api.github.com/repositories/790295432/releases?per_page=100&page=8>; rel=\"last\", <https://api.github.com/repositories/790295432/releases?per_page=100&page=1>; rel=\"first\""));
    }
    
    @Test
    public void testLinkToNextPageFromLaste() {
        assertNull(
                repository.getNextPageURL("<https://api.github.com/repositories/790295432/releases?per_page=100&page=7>; rel=\"prev\", <https://api.github.com/repositories/790295432/releases?per_page=100&page=1>; rel=\"first\""));
    }
    
    /**
     * GitHub's {@code link} header on page 10 still advertises page 11 although the REST API refuses to serve results
     * beyond the first 1000 with HTTP response code 422.
     */
    @Test
    public void testLinkToNextPageBeyondFirstThousandResultsIsRecognized() {
        final String nextPageURL = repository.getNextPageURL("<https://api.github.com/repositories/790295432/releases?per_page=100&page=9>; rel=\"prev\", <https://api.github.com/repositories/790295432/releases?per_page=100&page=11>; rel=\"next\", <https://api.github.com/repositories/790295432/releases?per_page=100&page=14>; rel=\"last\", <https://api.github.com/repositories/790295432/releases?per_page=100&page=1>; rel=\"first\"");
        assertEquals("https://api.github.com/repositories/790295432/releases?per_page=100&page=11", nextPageURL);
        assertTrue(repository.isBeyondRestPaginationWindow(nextPageURL));
    }
    
    @Test
    public void testRestPaginationWindow() {
        assertFalse(repository.isBeyondRestPaginationWindow("https://api.github.com/repos/SAP/sailing-analytics/releases?per_page=100"));
        assertFalse(repository.isBeyondRestPaginationWindow("https://api.github.com/repositories/790295432/releases?per_page=100&page=10"));
        assertTrue(repository.isBeyondRestPaginationWindow("https://api.github.com/repositories/790295432/releases?per_page=100&page=11"));
        // GitHub's default page size is 30, so page 34 starts with result 991 and page 35 with result 1021
        assertFalse(repository.isBeyondRestPaginationWindow("https://api.github.com/repositories/790295432/releases?page=34"));
        assertTrue(repository.isBeyondRestPaginationWindow("https://api.github.com/repositories/790295432/releases?page=35"));
    }
    
    @Test
    public void testReleasesFromGraphQLResponse() throws ParseException {
        final String downloadBaseURL = "https://github.com/SAP/sailing-analytics/releases/download/main-202612111001/";
        final JSONObject response = (JSONObject) new JSONParser().parse("{\"data\":{\"repository\":{\"releases\":{\"nodes\":["
                + "{\"name\":\"main-202612111001\",\"publishedAt\":\"2026-12-11T10:02:40Z\",\"releaseAssets\":{\"nodes\":["
                + "{\"name\":\"main-202612111001.tar.gz\",\"contentType\":\"application/x-tar\",\"downloadUrl\":\""+downloadBaseURL+"main-202612111001.tar.gz\"},"
                + "{\"name\":\"release-notes.txt\",\"contentType\":\"text/plain\",\"downloadUrl\":\""+downloadBaseURL+"release-notes.txt\"}]}},"
                + "{\"name\":\"main-202612121500\",\"publishedAt\":null,\"releaseAssets\":{\"nodes\":[]}}],"
                + "\"pageInfo\":{\"hasNextPage\":true,\"endCursor\":\"Y3Vyc29yOnYyOpK0MjAyNi0xMi0xMVQwNzoxNTowM1rOHH163w==\"}}}}}");
        final ReleasesPage page = repository.getReleasesPageFromGraphQLResponse(response);
        // the draft release without publishing time point is skipped
        assertEquals(1, page.getPublishingTimePointsAndReleases().size());
        final Pair<TimePoint, GithubRelease> publishedAtAndRelease = page.getPublishingTimePointsAndReleases().get(0);
        assertEquals("main-202612111001", publishedAtAndRelease.getB().getName());
        assertEquals(Instant.parse("2026-12-11T10:02:40Z").toEpochMilli(), publishedAtAndRelease.getA().asMillis());
        assertEquals(downloadBaseURL+"main-202612111001.tar.gz", publishedAtAndRelease.getB().getDeployableArchiveURL().toString());
        assertEquals(downloadBaseURL+"release-notes.txt", publishedAtAndRelease.getB().getReleaseNotesURL().toString());
        assertNotNull(page.getNextPageRequest());
    }
    
    @Test
    public void testNoNextPageAfterLastGraphQLResponse() throws ParseException {
        final JSONObject response = (JSONObject) new JSONParser().parse("{\"data\":{\"repository\":{\"releases\":{\"nodes\":[],"
                + "\"pageInfo\":{\"hasNextPage\":false,\"endCursor\":null}}}}}");
        assertNull(repository.getReleasesPageFromGraphQLResponse(response).getNextPageRequest());
    }
    
    @Test
    public void testReleasesFromTagRefs() throws ParseException {
        final JSONArray tagRefs = (JSONArray) new JSONParser().parse("["
                + "{\"ref\":\"refs/tags/beginning-of-junit4-to-junit5-migration\"},"
                + "{\"ref\":\"refs/tags/bug6127-202507060943\"},"
                + "{\"ref\":\"refs/tags/main-202507060943\"}]");
        final List<Pair<TimePoint, GithubRelease>> publishedAtAndReleases = repository.getPublishedAtAndReleasesFromTagRefs(tagRefs);
        assertEquals(2, publishedAtAndReleases.size());
        assertEquals("bug6127-202507060943", publishedAtAndReleases.get(0).getB().getName());
        assertEquals("main-202507060943", publishedAtAndReleases.get(1).getB().getName());
        for (final Pair<TimePoint, GithubRelease> publishedAtAndRelease : publishedAtAndReleases) {
            assertEquals(Instant.parse("2025-07-06T09:43:00Z").toEpochMilli(), publishedAtAndRelease.getA().asMillis());
        }
        // download URLs follow the same convention as those of releases obtained by name
        assertEquals(repository.getRelease("main-202507060943").getDeployableArchiveURL().toString(),
                publishedAtAndReleases.get(1).getB().getDeployableArchiveURL().toString());
    }
    
    /**
     * Simulates the transition from the last REST page to the releases derived from tags without contacting GitHub.
     * The oldest release on the REST page, {@code main-202501011200}, shows up again among the tags, with its tag time
     * stamp two minutes before its publishing time point; it must be enumerated only once. Two releases derived from
     * tags share the same time stamp and must both be enumerated.
     */
    @Test
    public void testTransitionFromRestPagesToTagsYieldsEachReleaseOnce() {
        final GithubReleasesRepository repositoryWithSimulatedPages = new GithubReleasesRepository("SAP", "sailing-analytics", MAIN, ()->null) {
            @Override
            ReleasesPageRequest getNewestReleasesPageRequest() {
                final ReleasesPageRequest releasesFromTagsRequest = ()->new ReleasesPage(Arrays.asList(
                        createReleaseFromTag("main-202501011200"), createReleaseFromTag("main-202412311200"),
                        createReleaseFromTag("bug6127-202412311200")), /* next page request */ null);
                return ()->new ReleasesPage(Arrays.asList(
                        createPublishedRelease("main-202501021200", "2025-01-02T12:01:30Z"),
                        createPublishedRelease("main-202501011200", "2025-01-01T12:02:00Z")), releasesFromTagsRequest);
            }
        };
        final List<String> releaseNames = new ArrayList<>();
        for (final Release release : repositoryWithSimulatedPages) {
            releaseNames.add(release.getName());
        }
        assertEquals(Arrays.asList("main-202501021200", "main-202501011200", "main-202412311200", "bug6127-202412311200"), releaseNames);
    }
    
    private static Pair<TimePoint, GithubRelease> createPublishedRelease(final String name, final String publishedAtISO) {
        return new Pair<>(TimePoint.of(Instant.parse(publishedAtISO).toEpochMilli()),
                new GithubRelease(name, "https://example.com/"+name+".tar.gz", "https://example.com/release-notes.txt"));
    }
    
    private static Pair<TimePoint, GithubRelease> createReleaseFromTag(final String name) {
        final GithubRelease release = new GithubRelease(name, "https://example.com/"+name+".tar.gz", "https://example.com/release-notes.txt");
        return new Pair<>(release.getCreationDate(), release);
    }
    
    /**
     * Enumerates all releases through the GraphQL API, which requires the {@code GITHUB_TOKEN} environment variable to
     * hold a valid token; skipped otherwise.
     */
    @Test
    public void testAllReleasesThroughGraphQL() {
        final String githubToken = System.getenv("GITHUB_TOKEN");
        assumeTrue(Util.hasLength(githubToken), "GITHUB_TOKEN not set");
        assertAllReleasesEnumerated(new GithubReleasesRepository(REPOSITORY_WITH_MORE_THAN_THOUSAND_RELEASES_OWNER,
                REPOSITORY_WITH_MORE_THAN_THOUSAND_RELEASES_NAME, MAIN, ()->githubToken));
    }
    
    /**
     * Enumerates all releases anonymously, through the REST API for the newest 1000 and through the tags for the older
     * ones. This takes eleven requests from the anonymous rate limit of 60 requests per hour.
     */
    @Disabled("Goes against a harsh GitHub rate limit of 60 requests per hour, so enable only for one-time manual tests")
    @Test
    public void testAllReleasesThroughRestApiAndTags() {
        assertAllReleasesEnumerated(new GithubReleasesRepository(REPOSITORY_WITH_MORE_THAN_THOUSAND_RELEASES_OWNER,
                REPOSITORY_WITH_MORE_THAN_THOUSAND_RELEASES_NAME, MAIN, ()->null));
    }
    
    private void assertAllReleasesEnumerated(final GithubReleasesRepository repositoryToEnumerate) {
        final Set<String> releaseNames = new HashSet<>();
        int numberOfReleases = 0;
        for (final Release release : repositoryToEnumerate) {
            releaseNames.add(release.getName());
            numberOfReleases++;
        }
        assertEquals(numberOfReleases, releaseNames.size(), "Some releases were enumerated more than once");
        assertTrue(numberOfReleases > 1000, "Expected more than the 1000 releases the REST API serves but got "+numberOfReleases);
        assertTrue(releaseNames.contains(OLD_DOCKER_17_RELEASE_NAME));
    }
    
    @Test
    public void testConcurrentAccess() throws InterruptedException, ExecutionException {
        final ScheduledExecutorService threadPool = ThreadPoolUtil.INSTANCE.createForegroundTaskThreadPoolExecutor(10, getClass().getName()+":testConcurrentAccess()");
        final Map<String, Future<Release>> futures = new HashMap<>();
        final String[] prefixes = new String[] { "main", "docker-25", "docker-24", "docker-21", "docker-17" };
        for (final String prefix : prefixes) {
            futures.put(prefix, threadPool.submit(()->repository.getLatestRelease(prefix)));
        }
        for (final String prefix : prefixes) {
            assertNotNull(futures.get(prefix).get());
            assertEquals(prefix, futures.get(prefix).get().getBaseName());
        }
        threadPool.shutdown();
    }
}
