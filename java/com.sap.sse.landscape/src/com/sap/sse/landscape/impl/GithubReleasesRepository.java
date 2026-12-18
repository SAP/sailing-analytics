package com.sap.sse.landscape.impl;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.Supplier;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;

import com.sap.sse.common.Duration;
import com.sap.sse.common.TimePoint;
import com.sap.sse.common.Util;
import com.sap.sse.common.Util.Pair;
import com.sap.sse.landscape.Release;
import com.sap.sse.landscape.ReleaseRepository;
import com.sap.sse.util.HttpUrlConnectionHelper;
import com.sap.sse.util.HttpUrlConnectionHelper.OutputStreamConsumer;

/**
 * Can enumerate the {@link Release}s published by a GitHub repository and search releases whose name starts with a
 * specific prefix. This assumes a public GitHub repository where releases can be freely downloaded from
 * <code>https://github.com/{owner}/{repo}/releases/download/{release-name}</code>. Releases are enumerated in
 * descending chronological order, so newest releases first. With this, we can cache old results and try to get along
 * with the harsh rate limit of only 60 requests per hour when used without authentication.
 * <p>
 * 
 * <b>Three sources of release information.</b> GitHub offers several ways to list releases, each with its own
 * limitation, so this class uses them in the following order of preference:
 * <ol>
 * <li>If the {@code GITHUB_TOKEN} environment variable holds a valid token, the GraphQL API at
 * {@code https://api.github.com/graphql} is used. Its cursor-based pagination delivers <em>all</em> releases with their
 * exact publishing time points and asset download URLs. The GraphQL API, however, always requires authentication; it
 * rejects anonymous requests with HTTP response code 403 and an invalid token with 401. See
 * {@link #loadGraphQLReleasesPage(String)}.</li>
 * <li>Without a (valid) token, or if a GraphQL request fails for another reason, the REST end point
 * {@code /repos/{owner}/{repo}/releases} is used, with the token if one is configured and anonymously otherwise. This
 * end point serves only the first {@link #MAXIMUM_NUMBER_OF_RESULTS_AVAILABLE_THROUGH_REST_PAGINATION 1000} results of
 * its paginated list; requesting a page beyond that window fails with HTTP response code 422 ("Only the first 1000
 * results are available"), although the {@code link} header of the last page within the window still advertises a
 * next page. See {@link #loadRestReleasesPage(String)} and {@link #isBeyondRestPaginationWindow(String)}.</li>
 * <li>Releases older than the newest 1000 are therefore derived from the repository's tags, all of which the end point
 * {@code /repos/{owner}/{repo}/git/matching-refs/tags/} delivers in a single response. Release tags are named like
 * their releases, as <code>{prefix}-{yyyyMMddHHmm}</code> with a UTC time stamp, so the tag name tells the release's
 * {@link Release#getCreationDate() creation time point}, and the download URLs follow the same convention that
 * {@link #getRelease(String)} uses. Two limitations apply: the time stamp has only minute precision and precedes the
 * actual publishing time point by a few minutes; and a tag whose release has been deleted, or for which no release
 * was ever published, still produces a release object whose download URLs will not resolve. Checking each tag for an
 * existing release would cost one request per tag, which the anonymous rate limit cannot afford. See
 * {@link #loadReleasesFromTags()}.</li>
 * </ol>
 * Each page loaded is represented as a {@link ReleasesPage} which knows, in the form of a {@link ReleasesPageRequest},
 * how to load the next older page, potentially from the next source in the order above. Should a GraphQL request fail
 * in the middle of an enumeration, loading restarts with the first REST page. This is correct because only releases
 * older than the oldest one cached are added (see {@link #loadPageWithNextOlderReleases()}), though it costs
 * additional requests.
 * <p>
 * 
 * Due to the harsh rate limits we restrict loading even of the first page to once every two minutes; multiple requests
 * within this duration will be answered from the cache. With this, a single instance of this class will typically
 * request <em>all</em> releases only once, cache all these releases, and then look for newer releases at most every two
 * minutes, thereby staying well within limits.
 * <p>
 * 
 * Enumerating the releases works through the inner class {@link ReleaseIterator}. If the last loading request for the
 * first page happened more than those two minutes ago, another such request will be made and the new, yet uncached
 * releases obtained from it will be added to the cache. Then, enumeration starts on the cache, delivering the newest
 * release first. When the oldest cached element has been delivered through the iterator, the next action depends on
 * whether or not the cache {@link #cacheContainsOldestRelease contains the oldest release} already. If so, no older
 * release can exist, and iteration ends. Otherwise, more requests for further pages are sent until no more pages are
 * found or releases older than the so far oldest release from the cache are found and added to the cache. Iteration
 * then continues on the cache again.
 * <p>
 * 
 * The class is thread-safe in that it allows multiple threads to obtain iterators on a single instance of this class.
 * The loading and caching of releases pages from GitHub, the invocation of the {@link #iterator()} method and the
 * {@link ReleaseIterator#hasNext()} and {@link ReleaseIterator#next()} methods all obtain this object's monitor
 * ({@code synchronized}). This may cause one iterator having to wait for another iterator's implicit loading actions.
 * No other lock is acquired while holding the monitor.
 * <p>
 * 
 * @author Axel Uhl (d043530)
 */
public class GithubReleasesRepository extends AbstractReleaseRepository implements ReleaseRepository {
    private final static Logger logger = Logger.getLogger(GithubReleasesRepository.class.getName());
    private static final SimpleDateFormat isoDateTimeFormat = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssX");
    private final static String GITHUB_API_BASE_URL = "https://api.github.com";
    private final static String GITHUB_GRAPHQL_URL = GITHUB_API_BASE_URL+"/graphql";
    private final static String GITHUB_BASE_URL = "https://github.com";
    private final static int NUMBER_OF_RELEASES_PER_PAGE = 100; // default would be 30; maximum is 100
    private final static Duration REQUEST_TIMEOUT = Duration.ONE_MINUTE.times(10);
    
    /**
     * The GitHub REST API serves only the first 1000 results of a paginated list such as {@code /releases}; see the
     * class comment.
     */
    private static final int MAXIMUM_NUMBER_OF_RESULTS_AVAILABLE_THROUGH_REST_PAGINATION = 1000;
    
    private static final int GITHUB_DEFAULT_NUMBER_OF_RESULTS_PER_PAGE = 30;
    
    /**
     * Our releases have two assets: the archive and the release notes. The limit leaves room for a few more.
     */
    private static final int MAXIMUM_NUMBER_OF_ASSETS_PER_RELEASE = 20;
    
    /**
     * Requests a page of releases, newest first, starting after the {@code $cursor} or with the newest release if the
     * cursor is {@code null}. The fields requested correspond to those read from the REST API's {@code /releases}
     * response, so both can be converted by {@link #getPublishedAtAndRelease(String, String, JSONArray, String, String)}.
     */
    private static final String RELEASES_GRAPHQL_QUERY = "query($owner: String!, $name: String!, $cursor: String) {"
            + " repository(owner: $owner, name: $name) {"
            + " releases(first: "+NUMBER_OF_RELEASES_PER_PAGE+", after: $cursor, orderBy: {field: CREATED_AT, direction: DESC}) {"
            + " nodes { name publishedAt releaseAssets(first: "+MAXIMUM_NUMBER_OF_ASSETS_PER_RELEASE+") { nodes { name contentType downloadUrl } } }"
            + " pageInfo { hasNextPage endCursor } } } }";
    
    private static final String TAG_REF_PREFIX = "refs/tags/";
    
    /**
     * Tags that are named like releases, as <code>{prefix}-{yyyyMMddHHmm}</code>; other tags, such as
     * {@code beginning-of-junit4-to-junit5-migration}, are not considered by {@link #loadReleasesFromTags()}.
     */
    private static final Pattern RELEASE_TAG_NAME_PATTERN = Pattern.compile("^.+-[0-9]{12}$");
    
    /**
     * Orders the keys of {@link #releasesByPublishingTimePointAndName} by publishing time point and then by release
     * name. The name is required to tell apart releases with equal time points, which is common for releases derived
     * from tags with their minute-precision time stamps; e.g., {@code bug6127-202507060943} and
     * {@code main-202507060943} were built in the same minute.
     */
    private static final Comparator<Pair<TimePoint, String>> RELEASE_KEY_COMPARATOR = Comparator
            .comparing((Pair<TimePoint, String> key)->key.getA()).thenComparing(key->key.getB());
    
    /**
     * Content types under which the release {@code .tar.gz} archive asset may be published on GitHub. Historically the
     * release workflow set {@code application/x-tar} explicitly; when the type is inferred from the file extension it
     * instead becomes {@code application/gzip} (the value the {@code mime-types} library returns for {@code .gz}). Other
     * types are commonly seen in the wild for a gzip-compressed tar. We accept all of them so the archive asset is found
     * regardless of which producer variant published the release.
     */
    private final static Set<String> ARCHIVE_ASSET_CONTENT_TYPES = new HashSet<>(Arrays.asList("application/x-tar", "application/gzip",
            "application/x-gzip", "application/x-compressed-tar"));
    private final String owner;
    private final String repositoryName;
    
    /**
     * Delivers the token used to authenticate GitHub requests; may deliver {@code null} or an empty string, meaning
     * that requests are sent anonymously and the GraphQL API cannot be used.
     */
    private final Supplier<String> githubTokenSupplier;
    
    /**
     * The cache of releases as loaded from GitHub. The cache is filled when iterating using a {@link ReleaseIterator},
     * by loading pages of release records, converting them to {@link GithubRelease} objects and storing them in this
     * cache. The keys are pairs of publishing time point and release name, ordered by {@link #RELEASE_KEY_COMPARATOR}.
     * <p>
     * 
     * The cache does not guarantee to contain the newest releases, nor does it guarantee to go back all the way to the
     * oldest release. Its contents are contiguous in the sense of how the releases are returned by the GitHub API in
     * descending order of publication, from new to old. In other words, if there is a release cached that was published
     * at time point {@code t1} and another at a later time point {@code t2}, then the cache is guaranteed to contain
     * all releases published in the time range {@code [t1:t2]} (inclusive).
     * <p>
     * 
     * Should a {@link ReleaseIterator} have enumerated all releases back to the oldest one, the
     * {@link #cacheContainsOldestRelease} flag will be set to {@code true} which means that when an iteration has
     * reached the oldest release in the cache, iteration is complete, and no further page loading is necessary
     * to complete the iteration.
     */
    private final ConcurrentNavigableMap<Pair<TimePoint, String>, Release> releasesByPublishingTimePointAndName;
    
    private boolean cacheContainsOldestRelease;
    
    /**
     * If {@link #cacheContainsOldestRelease} is {@code false}, meaning the cache hasn't seen all releases back to the oldest
     * one, this field holds the request for the next page to load that will obtain older releases. Note that if newer releases
     * have been published since loading the so far oldest cached releases, one or more newer releases may have slipped
     * into that next page. But page loading of older releases will add only releases effectively older than the oldest
     * release in the cache so far.<p>
     * 
     * It is {@code null} until {@link #fillCacheWithNewestReleases()} has loaded the first page into the empty cache,
     * and it is {@code null} again if {@link #cacheContainsOldestRelease} is {@code true}.
     */
    private ReleasesPageRequest nextPageRequestForOlderReleases;
    
    private TimePoint lastFetchOfNewestReleases;
    
    private final static Duration RELOAD_NEWEST_RELEASES_AFTER_DURATION = Duration.ONE_MINUTE.times(2);
    
    /**
     * A page of releases as loaded from one of the sources described in the {@link GithubReleasesRepository class
     * comment}, ordered from newest to oldest, together with the {@link ReleasesPageRequest request} that loads the next
     * older page, or {@code null} if this page contains the oldest release.
     */
    static class ReleasesPage {
        private final List<Pair<TimePoint, GithubRelease>> publishingTimePointsAndReleases;
        private final ReleasesPageRequest nextPageRequest;
        
        ReleasesPage(final List<Pair<TimePoint, GithubRelease>> publishingTimePointsAndReleases, final ReleasesPageRequest nextPageRequest) {
            this.publishingTimePointsAndReleases = publishingTimePointsAndReleases;
            this.nextPageRequest = nextPageRequest;
        }
        
        List<Pair<TimePoint, GithubRelease>> getPublishingTimePointsAndReleases() {
            return publishingTimePointsAndReleases;
        }
        
        ReleasesPageRequest getNextPageRequest() {
            return nextPageRequest;
        }
    }
    
    /**
     * Loads one {@link ReleasesPage}. Implementations capture what is needed to find the page, such as a GraphQL cursor
     * or a REST page URL, so that callers such as {@link GithubReleasesRepository#loadPageWithNextOlderReleases()} need
     * not know which source a page comes from.
     */
    @FunctionalInterface
    interface ReleasesPageRequest {
        ReleasesPage load() throws IOException, ParseException;
    }
    
    /**
     * If {@link GithubReleasesRepository#lastFetchOfNewestReleases} is {@code null} or older than the
     * {@link GithubReleasesRepository#RELOAD_NEWEST_RELEASES_AFTER_DURATION}, the page with newest releases is actually
     * loaded. Otherwise, we assume that within the
     * {@link GithubReleasesRepository#RELOAD_NEWEST_RELEASES_AFTER_DURATION} interval changes are sufficiently
     * unlikely, so we will set the {@link #cachedReleasesIterator} to directly serve the current contents of the cache.
     * <p>
     * 
     * Always fetches the page with the newest releases and starts constructing and
     * {@link GithubReleasesRepository#releasesByPublishingTimePointAndName caching} releases, until a publishing time point
     * overlap with {@link GithubReleasesRepository#releasesByPublishingTimePointAndName} is found. Iteration then starts from
     * that cache. If the iterator has returned all elements from the cache going backwards in publishing history, and
     * {@link GithubReleasesRepository#cacheContainsOldestRelease} is {@code false}, indicating that the cache does not
     * go back to the "beginning of time," and still more elements are requested from this iterator, pages of releases
     * need to get loaded again until we find even older releases than the oldest one from the cache. The
     * loaded elements will be added to the cache, and a new internal iterator is launched on the cache starting from
     * the then loaded element.
     * <p>
     * 
     * All releases found by loading a page are added to the
     * {@link GithubReleasesRepository#releasesByPublishingTimePointAndName} cache. If the page with the oldest sequence of
     * releases has been loaded (there is no next page then anymore), the
     * {@link GithubReleasesRepository#cacheContainsOldestRelease} flag is set to {@code true}.
     * 
     * @author Axel Uhl (d043530)
     *
     */
    private class ReleaseIterator implements Iterator<Release> {
        /**
         * Used to enumerate the cached elements; will get assigned a new iterator after having reached the "old" end of
         * the cache and {@link GithubReleasesRepository#loadPageWithNextOlderReleases() loading more older releases}.
         */
        private Iterator<Release> cachedReleasesIterator;
        
        private ReleaseIterator() throws MalformedURLException, IOException, ParseException {
            synchronized (GithubReleasesRepository.this) {
                final TimePoint now = TimePoint.now();
                if (lastFetchOfNewestReleases != null && lastFetchOfNewestReleases.until(now)
                        .compareTo(RELOAD_NEWEST_RELEASES_AFTER_DURATION) < 0) {
                    logger.fine(()->"No need to fetch page with newest releases; did that at "+lastFetchOfNewestReleases);
                } else {
                    logger.fine(()->"Need to fetch page with newest releases because last request was at "+
                            (lastFetchOfNewestReleases==null?"<never>":lastFetchOfNewestReleases));
                    fillCacheWithNewestReleases();
                    lastFetchOfNewestReleases = now;
                }
                cachedReleasesIterator = releasesByPublishingTimePointAndName.descendingMap().values().iterator();
            }
        }
        
        @Override
        public boolean hasNext() {
            synchronized (GithubReleasesRepository.this) {
                // - we're delivering from the cache and the cache has more elements, or
                // - we've reached the end of the cache but the cache doesn't contain the oldest release so we can load more pages
                return cachedReleasesIterator.hasNext() || !cacheContainsOldestRelease;
            }
        }

        @Override
        public Release next() {
            synchronized (GithubReleasesRepository.this) {
                final Release result;
                if (cachedReleasesIterator.hasNext()) {
                    result = cachedReleasesIterator.next();
                } else {
                    if (cacheContainsOldestRelease) {
                        throw new NoSuchElementException();
                    } else {
                        final Pair<TimePoint, String> oldestReleaseSoFar = releasesByPublishingTimePointAndName.firstKey();
                        try {
                            loadPageWithNextOlderReleases();
                        } catch (IOException | ParseException e) {
                            throw new RuntimeException(e);
                        }
                        cachedReleasesIterator = releasesByPublishingTimePointAndName.headMap(oldestReleaseSoFar).descendingMap().values().iterator();
                        if (!cachedReleasesIterator.hasNext()) {
                            throw new NoSuchElementException();
                        } else {
                            result = cachedReleasesIterator.next();
                        }
                    }
                }
                return result;
            }
        }
    }
    
    /**
     * Uses the {@code GITHUB_TOKEN} environment variable, if set, to authenticate requests to GitHub.
     */
    public GithubReleasesRepository(final String owner, final String repositoryName, final String defaultReleaseNamePrefix) {
        this(owner, repositoryName, defaultReleaseNamePrefix, ()->System.getenv("GITHUB_TOKEN"));
    }
    
    /**
     * Allows tests to control the token, and with it which of the sources described in the class comment is used.
     * 
     * @param githubTokenSupplier
     *            delivers the token used to authenticate requests to GitHub; may deliver {@code null} or an empty string
     *            for anonymous requests, which rules out the GraphQL API
     */
    GithubReleasesRepository(final String owner, final String repositoryName, final String defaultReleaseNamePrefix,
            final Supplier<String> githubTokenSupplier) {
        super(defaultReleaseNamePrefix);
        this.owner = owner;
        this.repositoryName = repositoryName;
        this.githubTokenSupplier = githubTokenSupplier;
        this.releasesByPublishingTimePointAndName = new ConcurrentSkipListMap<>(RELEASE_KEY_COMPARATOR);
        this.cacheContainsOldestRelease = false;
        this.nextPageRequestForOlderReleases = null;
        this.lastFetchOfNewestReleases = null;
    }
    
    /**
     * @return a request for the page with the newest releases, trying the GraphQL API first; see the class comment.
     *         Tests may override this to provide pages without contacting GitHub.
     */
    ReleasesPageRequest getNewestReleasesPageRequest() {
        return ()->loadGraphQLReleasesPage(/* cursor */ null);
    }
    
    /**
     * Loads a page of up to {@link #NUMBER_OF_RELEASES_PER_PAGE} releases through the GraphQL API, starting after
     * {@code cursor}, or with the newest release if {@code cursor} is {@code null}. If no token is configured or the
     * GraphQL request fails, the first page of the REST end point is loaded instead; see the class comment for why
     * restarting with the newest releases is correct.
     * <p>
     * 
     * The method makes no changes to the cache or any other state of this instance.
     */
    private synchronized ReleasesPage loadGraphQLReleasesPage(final String cursor) throws IOException, ParseException {
        final String githubToken = githubTokenSupplier.get();
        final JSONObject graphQLResponse;
        if (Util.hasLength(githubToken)) {
            graphQLResponse = postReleasesGraphQLQuery(cursor, githubToken);
        } else {
            logger.fine("No GitHub token configured; the GraphQL API requires one, so using the REST API instead");
            graphQLResponse = null;
        }
        final ReleasesPage result;
        if (graphQLResponse != null) {
            result = getReleasesPageFromGraphQLResponse(graphQLResponse);
        } else {
            result = loadRestReleasesPage(getReleasesURL());
        }
        return result;
    }
    
    /**
     * Posts the {@link #RELEASES_GRAPHQL_QUERY} with {@code cursor} to the GraphQL API.
     * 
     * @return the parsed response if it contains the requested releases; {@code null} if the request failed, e.g.
     *         because the token was rejected or GraphQL errors were reported, in which case a warning has been logged
     */
    private JSONObject postReleasesGraphQLQuery(final String cursor, final String githubToken) {
        final JSONObject variables = new JSONObject();
        variables.put("owner", owner);
        variables.put("name", repositoryName);
        variables.put("cursor", cursor);
        final JSONObject request = new JSONObject();
        request.put("query", RELEASES_GRAPHQL_QUERY);
        request.put("variables", variables);
        final byte[] requestBody = request.toJSONString().getBytes(StandardCharsets.UTF_8);
        final OutputStreamConsumer requestBodyWriter = outputStream->outputStream.write(requestBody);
        JSONObject result;
        try {
            logger.info("Requesting releases through GraphQL"+(cursor == null ? "" : " after cursor "+cursor));
            final HttpURLConnection connection = (HttpURLConnection) HttpUrlConnectionHelper.redirectConnectionWithBearerToken(
                    new URL(GITHUB_GRAPHQL_URL), REQUEST_TIMEOUT, /* request method */ "POST", githubToken,
                    /* content type */ "application/json", Optional.of(requestBodyWriter));
            if (connection.getResponseCode() == HttpURLConnection.HTTP_OK) {
                final JSONObject response;
                try (final InputStreamReader reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                    response = (JSONObject) new JSONParser().parse(reader);
                }
                if (containsReleases(response)) {
                    result = response;
                } else {
                    logger.warning("GraphQL request for releases failed; falling back to the REST API. Errors: "+response.get("errors"));
                    result = null;
                }
            } else {
                logger.warning("GraphQL request for releases failed with HTTP response code "+connection.getResponseCode()
                        +"; falling back to the REST API");
                connection.disconnect();
                result = null;
            }
        } catch (IOException | ParseException e) {
            logger.warning("GraphQL request for releases failed; falling back to the REST API: "+e.getMessage());
            result = null;
        }
        return result;
    }
    
    private boolean containsReleases(final JSONObject graphQLResponse) {
        final Object data = graphQLResponse.get("data");
        final Object repository = data instanceof JSONObject ? ((JSONObject) data).get("repository") : null;
        return graphQLResponse.get("errors") == null && repository instanceof JSONObject
                && ((JSONObject) repository).get("releases") instanceof JSONObject;
    }
    
    /**
     * Converts a successful response to the {@link #RELEASES_GRAPHQL_QUERY} into a {@link ReleasesPage} whose
     * {@link ReleasesPage#getNextPageRequest() next page request} continues with the response's end cursor. Draft
     * releases, which have no publishing time point yet and cannot be downloaded, are skipped.
     */
    ReleasesPage getReleasesPageFromGraphQLResponse(final JSONObject graphQLResponse) {
        final JSONObject releasesJson = (JSONObject) ((JSONObject) ((JSONObject) graphQLResponse.get("data")).get("repository")).get("releases");
        final List<Pair<TimePoint, GithubRelease>> publishingTimePointsAndReleases = new ArrayList<>();
        for (final Object releaseObject : (JSONArray) releasesJson.get("nodes")) {
            final JSONObject releaseJson = (JSONObject) releaseObject;
            if (releaseJson.get("publishedAt") != null) {
                publishingTimePointsAndReleases.add(getPublishedAtAndRelease(releaseJson.get("name").toString(),
                        releaseJson.get("publishedAt").toString(), (JSONArray) ((JSONObject) releaseJson.get("releaseAssets")).get("nodes"),
                        /* content type key */ "contentType", /* download URL key */ "downloadUrl"));
            }
        }
        final JSONObject pageInfo = (JSONObject) releasesJson.get("pageInfo");
        final ReleasesPageRequest nextPageRequest;
        if (Boolean.TRUE.equals(pageInfo.get("hasNextPage"))) {
            final String endCursor = pageInfo.get("endCursor").toString();
            nextPageRequest = ()->loadGraphQLReleasesPage(endCursor);
        } else {
            nextPageRequest = null;
        }
        return new ReleasesPage(publishingTimePointsAndReleases, nextPageRequest);
    }
    
    /**
     * Loads a page of releases from the REST end point at {@code pageURL}. The page's
     * {@link ReleasesPage#getNextPageRequest() next page request} loads the next REST page if the {@code link} header
     * names one within the {@link #isBeyondRestPaginationWindow(String) pagination window}, or
     * {@link #loadReleasesFromTags() derives the older releases from tags} if the next page lies beyond that window. It
     * is {@code null} if this was the last page, therefore containing the oldest releases. Draft releases, which have no
     * publishing time point yet and cannot be downloaded, are skipped.
     * <p>
     * 
     * The method makes no changes to the cache or any other state of this instance.
     */
    private synchronized ReleasesPage loadRestReleasesPage(final String pageURL) throws IOException, ParseException {
        logger.info("Requesting releases page "+pageURL);
        final URLConnection connection = openGetConnection(pageURL);
        final InputStream index = (InputStream) connection.getContent();
        checkRateLimit(connection);
        final String nextPageURL = getNextPageURLFromLinkHeader(connection);
        final ReleasesPageRequest nextPageRequest;
        if (nextPageURL == null) {
            logger.fine("This was the last page");
            nextPageRequest = null;
        } else if (isBeyondRestPaginationWindow(nextPageURL)) {
            logger.info("Next page "+nextPageURL+" is beyond the first "+MAXIMUM_NUMBER_OF_RESULTS_AVAILABLE_THROUGH_REST_PAGINATION
                    +" results the REST API serves; older releases will be derived from tags");
            nextPageRequest = this::loadReleasesFromTags;
        } else {
            logger.fine(()->"Next page will be "+nextPageURL);
            nextPageRequest = ()->loadRestReleasesPage(nextPageURL);
        }
        final List<Pair<TimePoint, GithubRelease>> publishingTimePointsAndReleases = new ArrayList<>();
        final JSONArray releasesJson;
        try (final InputStreamReader reader = new InputStreamReader(index, StandardCharsets.UTF_8)) {
            releasesJson = (JSONArray) new JSONParser().parse(reader);
        }
        for (final Object releaseObject : releasesJson) {
            final JSONObject releaseJson = (JSONObject) releaseObject;
            if (releaseJson.get("published_at") != null) {
                publishingTimePointsAndReleases.add(getPublishedAtAndRelease(releaseJson.get("name").toString(),
                        releaseJson.get("published_at").toString(), (JSONArray) releaseJson.get("assets"),
                        /* content type key */ "content_type", /* download URL key */ "browser_download_url"));
            }
        }
        return new ReleasesPage(publishingTimePointsAndReleases, nextPageRequest);
    }
    
    /**
     * Loads all tags of the repository and derives releases from those named like releases; see the class comment for
     * the limitations of this approach. The tags end point currently delivers all tags in one response; should it
     * paginate in the future, the pages named by the {@code link} header are followed. The resulting page has no
     * {@link ReleasesPage#getNextPageRequest() next page}.
     * <p>
     * 
     * The method makes no changes to the cache or any other state of this instance.
     */
    private synchronized ReleasesPage loadReleasesFromTags() throws IOException, ParseException {
        final List<Pair<TimePoint, GithubRelease>> publishingTimePointsAndReleases = new ArrayList<>();
        String nextPageURL = getTagsURL();
        while (nextPageURL != null) {
            logger.info("Requesting tags page "+nextPageURL);
            final URLConnection connection = openGetConnection(nextPageURL);
            final InputStream tags = (InputStream) connection.getContent();
            checkRateLimit(connection);
            try (final InputStreamReader reader = new InputStreamReader(tags, StandardCharsets.UTF_8)) {
                publishingTimePointsAndReleases.addAll(getPublishedAtAndReleasesFromTagRefs((JSONArray) new JSONParser().parse(reader)));
            }
            nextPageURL = getNextPageURLFromLinkHeader(connection);
        }
        publishingTimePointsAndReleases.sort((a, b)->RELEASE_KEY_COMPARATOR.compare(getKey(b), getKey(a)));
        return new ReleasesPage(publishingTimePointsAndReleases, /* next page request */ null);
    }
    
    /**
     * Derives releases from those of the tag references in {@code tagRefsJson}, as delivered by the
     * {@code git/matching-refs/tags/} end point, that match the {@link #RELEASE_TAG_NAME_PATTERN}. The time point of
     * each release is taken from its name, see {@link Release#getCreationDate()}.
     * 
     * @return the releases in the order of {@code tagRefsJson}
     */
    List<Pair<TimePoint, GithubRelease>> getPublishedAtAndReleasesFromTagRefs(final JSONArray tagRefsJson) {
        final List<Pair<TimePoint, GithubRelease>> result = new ArrayList<>();
        for (final Object tagRefObject : tagRefsJson) {
            final String ref = ((JSONObject) tagRefObject).get("ref").toString();
            final String tagName = ref.startsWith(TAG_REF_PREFIX) ? ref.substring(TAG_REF_PREFIX.length()) : ref;
            if (RELEASE_TAG_NAME_PATTERN.matcher(tagName).matches()) {
                final GithubRelease release = createRelease(tagName);
                result.add(new Pair<>(release.getCreationDate(), release));
            }
        }
        return result;
    }
    
    /**
     * Opens a GET connection to {@code url}. If the token is set, it is used as a bearer token for the GitHub request,
     * resulting in a higher rate limit. If no token is set, or if using the token results in a 401 response code
     * (authentication failed), an unauthenticated request is sent instead.
     */
    private URLConnection openGetConnection(final String url) throws IOException {
        final URLConnection connection;
        final String githubToken = githubTokenSupplier.get();
        if (Util.hasLength(githubToken)) {
            final HttpURLConnection authenticatedConnectionAttempt = (HttpURLConnection) HttpUrlConnectionHelper
                    .redirectConnectionWithBearerToken(new URL(url), githubToken);
            if (authenticatedConnectionAttempt.getResponseCode() == 401) {
                try {
                    authenticatedConnectionAttempt.disconnect();
                } catch (Exception e) {
                    logger.warning("Couldn't disconnect from Github: "+e.getMessage());
                }
                connection = HttpUrlConnectionHelper.redirectConnection(new URL(url));
            } else {
                connection = authenticatedConnectionAttempt;
            }
        } else {
            connection = HttpUrlConnectionHelper.redirectConnection(new URL(url));
        }
        return connection;
    }
    
    private void checkRateLimit(final URLConnection connection) {
        final String xRatelimitRemaining = connection.getHeaderField("x-ratelimit-remaining");
        logger.fine(()->""+xRatelimitRemaining+" requests left in this hour");
        if (xRatelimitRemaining != null && Integer.valueOf(xRatelimitRemaining) <= 0) {
            throw new RuntimeException("You hit the rate limit of "+connection.getHeaderField("x-ratelimit-limit"));
        }
    }
    
    private String getNextPageURLFromLinkHeader(final URLConnection connection) {
        final String linkHeader = connection.getHeaderField("link");
        return linkHeader == null ? null : getNextPageURL(linkHeader);
    }
    
    /**
     * Loads at least one page of releases, starting with the {@link #getNewestReleasesPageRequest() newest releases}.
     * The method ensures that a time-wise overlap with any pre-existing cache entries is established so that the cache
     * entries are a contiguous prefix of the list of all releases that exist in the repository.
     * <p>
     * 
     * In particular, if the cache is empty when this method is called, only the first page needs loading.
     * <p>
     * 
     * If the cache already contained one or more releases when this method is called, page loading continues
     * with the next page until a page contains a release published not after the newest release in the cache
     * at the time when this method was called, or until there are no more pages.
     */
    private synchronized void fillCacheWithNewestReleases() throws IOException, ParseException {
        final boolean cacheWasEmpty = releasesByPublishingTimePointAndName.isEmpty();
        final TimePoint publishingTimePointOfLatestReleaseSoFar = cacheWasEmpty ? null : releasesByPublishingTimePointAndName.lastKey().getA();
        ReleasesPageRequest nextPageRequest = getNewestReleasesPageRequest();
        boolean overlap = false;
        do {
            final ReleasesPage page = nextPageRequest.load();
            for (final Pair<TimePoint, GithubRelease> publishingTimePointAndRelease : page.getPublishingTimePointsAndReleases()) {
                overlap = !cacheWasEmpty && !publishingTimePointAndRelease.getA().after(publishingTimePointOfLatestReleaseSoFar);
                if (cacheWasEmpty || publishingTimePointAndRelease.getA().after(publishingTimePointOfLatestReleaseSoFar)) {
                    releasesByPublishingTimePointAndName.put(getKey(publishingTimePointAndRelease), publishingTimePointAndRelease.getB());
                }
            }
            nextPageRequest = page.getNextPageRequest();
            if (cacheWasEmpty) {
                rememberNextPageForOlderReleases(nextPageRequest);
            }
        } while (!cacheWasEmpty && !overlap && nextPageRequest != null);
    }

    private void rememberNextPageForOlderReleases(final ReleasesPageRequest nextPageRequest) {
        nextPageRequestForOlderReleases = nextPageRequest;
        if (nextPageRequest == null) {
            cacheContainsOldestRelease = true;
        }
    }
    
    /**
     * Loads the page requested by {@link #nextPageRequestForOlderReleases}, adjusting that very field to request either
     * the next older page or {@code null}, and adjusting {@link #cacheContainsOldestRelease} accordingly. Releases
     * older than the so far oldest release are added to the cache, unless a release with the same name is already
     * cached. The latter can happen where the pages delivered by the REST API end and those
     * {@link #loadReleasesFromTags() derived from tags} begin: a release's tag time stamp precedes its publishing time
     * point, so the oldest release delivered by the REST API is also found, seemingly a bit older, among the tags. If
     * {@link #cacheContainsOldestRelease} is {@code false}, the process continues until at least one older release has
     * been added to the cache.<p>
     * 
     * Precondition: {@code !}{@link #cacheContainsOldestRelease} {@code && }{@link #nextPageRequestForOlderReleases}{@code != null}
     */
    private synchronized void loadPageWithNextOlderReleases() throws IOException, ParseException {
        assert !cacheContainsOldestRelease;
        final Pair<TimePoint, String> keyOfOldestReleaseInCacheSoFar = releasesByPublishingTimePointAndName.firstKey();
        final Set<String> namesOfCachedReleases = new HashSet<>();
        for (final Release cachedRelease : releasesByPublishingTimePointAndName.values()) {
            namesOfCachedReleases.add(cachedRelease.getName());
        }
        boolean addedAtLeastOneReleaseToCache = false;
        do {
            final ReleasesPage page = nextPageRequestForOlderReleases.load();
            for (final Pair<TimePoint, GithubRelease> publishedAtAndRelease : page.getPublishingTimePointsAndReleases()) {
                final Pair<TimePoint, String> key = getKey(publishedAtAndRelease);
                if (RELEASE_KEY_COMPARATOR.compare(key, keyOfOldestReleaseInCacheSoFar) < 0 && !namesOfCachedReleases.contains(key.getB())) {
                    addedAtLeastOneReleaseToCache = true;
                    releasesByPublishingTimePointAndName.put(key, publishedAtAndRelease.getB());
                }
            }
            rememberNextPageForOlderReleases(page.getNextPageRequest());
        } while (!addedAtLeastOneReleaseToCache && !cacheContainsOldestRelease);            
    }
    
    private static Pair<TimePoint, String> getKey(final Pair<TimePoint, GithubRelease> publishingTimePointAndRelease) {
        return new Pair<>(publishingTimePointAndRelease.getA(), publishingTimePointAndRelease.getB().getName());
    }
    
    @Override
    public Release getLatestRelease(String releaseNamePrefix) {
        Release result = null;
        for (final Release release : this) { // invokes the iterator() method
            if (release.getBaseName().equals(releaseNamePrefix)) {
                result = release;
                break; // here we assume that releases are enumerated from newest to oldest
            }
        }
        return result;
    }

    private String getRepositoryPath() {
        return owner+"/"+repositoryName;
    }
    
    private String getReleasesURL() {
        return GITHUB_API_BASE_URL+"/repos/"+getRepositoryPath()+"/releases?per_page="+NUMBER_OF_RELEASES_PER_PAGE;
    }
    
    private String getTagsURL() {
        return GITHUB_API_BASE_URL+"/repos/"+getRepositoryPath()+"/git/matching-refs/tags/";
    }

    @Override
    public Release getRelease(String releaseName) {
        return createRelease(releaseName);
    }
    
    /**
     * Creates a release object for {@code releaseName} whose download URLs follow the conventional asset naming,
     * without asking GitHub whether such a release exists.
     */
    private GithubRelease createRelease(final String releaseName) {
        return new GithubRelease(releaseName, GITHUB_BASE_URL+"/"+getRepositoryPath()+"/releases/download/"+releaseName+"/"+releaseName+Release.ARCHIVE_EXTENSION,
                GITHUB_BASE_URL+"/"+getRepositoryPath()+"/releases/download/"+releaseName+"/"+Release.RELEASE_NOTES_FILE_NAME);
    }
    
    @Override
    public Iterator<Release> iterator() {
        try {
            return new ReleaseIterator();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Converts a release as delivered by either the REST or the GraphQL API, which name the asset fields differently.
     * 
     * @param assetsJson
     *            the release's assets, each a JSON object with a {@code name}, a content type under
     *            {@code contentTypeKey} and a download URL under {@code downloadUrlKey}
     */
    private Pair<TimePoint, GithubRelease> getPublishedAtAndRelease(final String name, final String publishedAtISO,
            final JSONArray assetsJson, final String contentTypeKey, final String downloadUrlKey) {
        final TimePoint publishedAt;
        try {
            publishedAt = TimePoint.of(isoDateTimeFormat.parse(publishedAtISO));
        } catch (java.text.ParseException e) {
            logger.warning("Couldn't read published_at time stamp for release "+name+": "+publishedAtISO);
            throw new RuntimeException(e);
        }
        String archiveDownloadURL = null;
        String releaseNotesURL = null;
        for (final Object archiveAsset : assetsJson) {
            final JSONObject archiveAssetJson = (JSONObject) archiveAsset;
            if (ARCHIVE_ASSET_CONTENT_TYPES.contains(archiveAssetJson.get(contentTypeKey))) {
                archiveDownloadURL = archiveAssetJson.get(downloadUrlKey).toString();
            } else if (Release.RELEASE_NOTES_FILE_NAME.equals(archiveAssetJson.get("name"))) {
                releaseNotesURL = archiveAssetJson.get(downloadUrlKey).toString();
            }
        }
        final GithubRelease release = new GithubRelease(name, archiveDownloadURL, releaseNotesURL);
        return new Pair<>(publishedAt, release);
    }

    private static final Pattern nextPagePattern = Pattern.compile(".*<([^<]*)>; rel=\"next\".*");
    private static final Pattern pageParameterPattern = Pattern.compile("[?&]page=([0-9]+)");
    private static final Pattern perPageParameterPattern = Pattern.compile("[?&]per_page=([0-9]+)");
    
    String getNextPageURL(String linkHeader) {
        final String result;
        final Matcher m = nextPagePattern.matcher(linkHeader);
        if (m.matches()) {
            result = m.group(1);
        } else {
            result = null;
        }
        return result;
    }
    
    /**
     * Tells whether the REST API page at {@code pageURL} would start at or beyond the
     * {@link #MAXIMUM_NUMBER_OF_RESULTS_AVAILABLE_THROUGH_REST_PAGINATION} results GitHub is willing to serve, so that
     * requesting it would only fail with HTTP response code 422. The page number and page size are read from the URL's
     * {@code page} and {@code per_page} parameters, defaulting to the first page and GitHub's default page size.
     */
    boolean isBeyondRestPaginationWindow(final String pageURL) {
        final Matcher pageMatcher = pageParameterPattern.matcher(pageURL);
        final Matcher perPageMatcher = perPageParameterPattern.matcher(pageURL);
        final int page = pageMatcher.find() ? Integer.parseInt(pageMatcher.group(1)) : 1;
        final int perPage = perPageMatcher.find() ? Integer.parseInt(perPageMatcher.group(1)) : GITHUB_DEFAULT_NUMBER_OF_RESULTS_PER_PAGE;
        return (long) (page - 1) * perPage >= MAXIMUM_NUMBER_OF_RESULTS_AVAILABLE_THROUGH_REST_PAGINATION;
    }
}
