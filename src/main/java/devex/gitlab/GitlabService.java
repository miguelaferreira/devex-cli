package devex.gitlab;

import io.micronaut.context.annotation.Value;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import reactor.core.publisher.Flux;
import io.vavr.control.Either;
import io.vavr.control.Option;
import lombok.extern.slf4j.Slf4j;

import jakarta.inject.Singleton;
import java.util.List;
import java.util.function.Function;

import static devex.http.HttpClientUtils.paginatedApiCall;

@Slf4j
@Singleton
public class GitlabService {

    private static final int MAX_ELEMENTS_PER_PAGE = 10;
    private static final String RESPONSE_HEADER_NEXT_PAGE = "X-Next-Page";
    private static final Function<HttpResponse<?>, String> NEXT_PAGE_EXTRACTOR_FUNCTION =
            response -> response.getHeaders().get(RESPONSE_HEADER_NEXT_PAGE);
    private static final String GROUP_DESCENDANTS_VERSION = "13.5";
    private static final String GROUP_NOT_FOUND = "Group not found";
    public static final String USER_NOT_FOUND = "User not found";
    private final GitlabClient client;
    private final String gitlabUrl;

    public GitlabService(GitlabClient client, @Value("${gitlab.url}") String gitlabUrl) {
        this.client = client;
        this.gitlabUrl = gitlabUrl;
    }

    public Either<String, GitlabGroup> findGroupBy(String search, GitlabGroupSearchMode by) {
        log.debug("Looking for group {}: {}", by.textualQualifier(), search);
        switch (by) {
            case ID:
                return getGroup(search);
            case FULL_PATH:
                // GitLab accepts the group's full path in place of its id (the client URL-encodes it).
                return getGroup(search);
            default:
                return findGroupByName(search, by);
        }
    }

    private Either<String, GitlabGroup> findGroupByName(String search, GitlabGroupSearchMode by) {
        final Either<String, GitlabGroup> topLevelGroup =
                searchGroup(by, search, pageIndex -> client.searchTopLevelGroups(search, true, MAX_ELEMENTS_PER_PAGE, pageIndex));
        if (topLevelGroup.isRight()) {
            return topLevelGroup;
        }
        // Not a top-level group: look through the groups at every level.
        return searchGroup(by, search, pageIndex -> client.searchGroups(search, true, MAX_ELEMENTS_PER_PAGE, pageIndex));
    }

    private Either<String, GitlabGroup> searchGroup(GitlabGroupSearchMode by, String search,
                                                    Function<Integer, Flux<HttpResponse<List<GitlabGroup>>>> apiCall) {
        final Flux<GitlabGroup> results = paginatedApiCall(apiCall, NEXT_PAGE_EXTRACTOR_FUNCTION);
        return results.filter(gitlabGroup -> by.groupPredicate(search).test(gitlabGroup))
                      .map(Either::<String, GitlabGroup>right)
                      .next()
                      .defaultIfEmpty(Either.left(GROUP_NOT_FOUND))
                      .block();
    }

    public Either<String, GitlabGroup> getGroup(String id) {
        try {
            return Option.ofOptional(client.getGroup(id)).toEither(GROUP_NOT_FOUND);
        } catch (HttpClientResponseException e) {
            final HttpStatus status = e.getStatus();
            log.warn("Unexpected status {} fetching GitLab group {}: {}, ", status.getCode(), id, status.getReason());
            return Either.left(e.getMessage());
        }
    }

    /**
     * Finds the projects in the personal namespace of a user, given the user's username or id.
     * Unlike the user details, these can be listed without a token, so this is also how the user is looked up.
     */
    public Either<String, Flux<GitlabProject>> findUserProjects(String usernameOrId) {
        log.debug("Looking for user with username or id: {}", usernameOrId);
        try {
            // An unknown user comes back as a 404, which the client reports as an error or as no response at all.
            if (client.userProjects(usernameOrId, 1, 1).blockFirst() == null) {
                return Either.left(USER_NOT_FOUND);
            }
        } catch (HttpClientResponseException e) {
            final HttpStatus status = e.getStatus();
            if (status.equals(HttpStatus.NOT_FOUND)) {
                return Either.left(USER_NOT_FOUND);
            }
            log.warn("Unexpected status {} fetching projects of GitLab user {}: {}, ", status.getCode(), usernameOrId, status.getReason());
            return Either.left(e.getMessage());
        }
        log.debug("Searching for projects of user '{}'", usernameOrId);
        final Function<Integer, Flux<HttpResponse<List<GitlabProject>>>> apiCall = pageIndex -> client.userProjects(usernameOrId, MAX_ELEMENTS_PER_PAGE, pageIndex);
        return Either.right(paginatedApiCall(apiCall, NEXT_PAGE_EXTRACTOR_FUNCTION));
    }

    public Flux<GitlabProject> getGitlabGroupProjects(GitlabGroup group) {
        log.debug("Searching for projects in group '{}'", group.getFullPath());
        final String groupId = group.getId();
        final Flux<GitlabProject> projects = getGroupProjects(groupId);
        final Flux<GitlabGroup> subGroups = getSubGroups(groupId);
        return Flux.mergeDelayError(32, projects, subGroups.flatMap(subGroup -> getGroupProjects(subGroup.getId())));
    }

    protected Flux<GitlabGroup> getSubGroups(String groupId) {
        log.trace("Retrieving sub-groups of '{}'", groupId);
        final Option<GitlabVersion> maybeVersion = getVersion();
        if (maybeVersion.isDefined()) {
            final GitlabVersion gitlabVersion = maybeVersion.get();
            if (gitlabVersion.isBefore(GROUP_DESCENDANTS_VERSION)) {
                log.trace("Retrieving sib-groups recursively because GitLab server version is '{}'", gitlabVersion.getVersion());
                return getSubGroupsRecursively(groupId);
            }
        } else {
            log.trace("Could not get GitLab server version, defaulting to retrieving sub-groups with descendant API.");
        }
        return getDescendantGroups(groupId);
    }

    private Option<GitlabVersion> getVersion() {
        try {
            final GitlabVersion version = client.version();
            log.debug("GitLab server at '{}' is running version '{}'", gitlabUrl, version);
            return Option.of(version);
        } catch (HttpClientResponseException e) {
            final HttpStatus status = e.getStatus();
            if (status.equals(HttpStatus.UNAUTHORIZED)) {
                log.debug("Could not detect GitLab server version without a valid token.");
            } else {
                log.warn("Unexpected status {} checking GitLab version: {}, ", status.getCode(), status.getReason());
            }
        }
        return Option.none();
    }

    protected Flux<GitlabGroup> getDescendantGroups(String groupId) {
        final Function<Integer, Flux<HttpResponse<List<GitlabGroup>>>> apiCall = pageIndex -> client.groupDescendants(groupId, true, MAX_ELEMENTS_PER_PAGE, pageIndex);
        return paginatedApiCall(apiCall, NEXT_PAGE_EXTRACTOR_FUNCTION);
    }

    protected Flux<GitlabGroup> getSubGroupsRecursively(String groupId) {
        final Function<Integer, Flux<HttpResponse<List<GitlabGroup>>>> apiCall = pageIndex -> client.groupSubGroups(groupId, true, MAX_ELEMENTS_PER_PAGE, pageIndex);
        final Flux<GitlabGroup> subGroups = paginatedApiCall(apiCall, NEXT_PAGE_EXTRACTOR_FUNCTION);
        return subGroups.flatMap(group -> Flux.just(group).mergeWith(getSubGroupsRecursively(group.getId())));
    }

    private Flux<GitlabProject> getGroupProjects(String groupId) {
        log.trace("Retrieving group '{}' projects", groupId);
        final Function<Integer, Flux<HttpResponse<List<GitlabProject>>>> apiCall = pageIndex -> client.groupProjects(groupId, true, MAX_ELEMENTS_PER_PAGE, pageIndex);
        return paginatedApiCall(apiCall, NEXT_PAGE_EXTRACTOR_FUNCTION);
    }
}
