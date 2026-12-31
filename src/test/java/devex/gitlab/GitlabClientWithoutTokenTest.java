package devex.gitlab;

import devex.TestBase;
import io.micronaut.context.annotation.Property;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.exceptions.HttpClientException;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import reactor.core.publisher.Flux;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import jakarta.inject.Inject;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SuppressWarnings("ResultOfMethodCallIgnored")
@MicronautTest
@Property(name = "gitlab.token") // clear the property
class GitlabClientWithoutTokenTest extends TestBase {

    public static final String PRIVATE_GROUP_ID = "12040044";
    public static final String PUBLIC_GROUP_ID = "11961707";
    public static final String PRIVATE_GROUP_NAME = "gitlab-clone-example-private";
    public static final String PUBLIC_GROUP_NAME = "gitlab-clone-example";
    public static final String USERNAME = "miguelaferreira";
    public static final String USER_ID = "627603";
    public static final String USER_NAMESPACE_PREFIX = USERNAME + "/";

    @Inject
    private GitlabClient client;

    @Test
    void searchGroups_privateGroup_withoutToken() {
        final Flux<HttpResponse<List<GitlabGroup>>> groups = client.searchGroups(PRIVATE_GROUP_NAME, true, 10, 1);

        final Iterable<HttpResponse<List<GitlabGroup>>> iterable = groups.toIterable();
        assertThat(iterable).hasSize(1);
        final HttpResponse<List<GitlabGroup>> response = iterable.iterator().next();
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.getBody()).isNotEmpty()
                                      .contains(List.of());
    }

    @Test
    void getGroup_privateGroup_withoutToken() {
        final Optional<GitlabGroup> maybeGroup = client.getGroup(PRIVATE_GROUP_ID);

        assertThat(maybeGroup).isEmpty();
    }

    @Test
    void searchTopLevelGroups_publicGroup() {
        final Flux<HttpResponse<List<GitlabGroup>>> groups = client.searchTopLevelGroups(PUBLIC_GROUP_NAME, true, 10, 1);

        final Iterable<HttpResponse<List<GitlabGroup>>> iterable = groups.toIterable();
        assertThat(iterable).hasSize(1);
        final HttpResponse<List<GitlabGroup>> response = iterable.iterator().next();
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.getBody()).isNotEmpty();
        assertThat(response.getBody().get()).extracting(GitlabGroup::getFullPath)
                                            .contains(PUBLIC_GROUP_NAME);
    }

    @Test
    void getGroup_publicGroup_withoutToken() {
        final Optional<GitlabGroup> maybeGroup = client.getGroup(PUBLIC_GROUP_ID);

        assertThat(maybeGroup).isNotEmpty();
        assertThat(maybeGroup.get().getId()).isEqualTo(PUBLIC_GROUP_ID);
        assertThat(maybeGroup.get().getName()).isEqualTo(PUBLIC_GROUP_NAME);
    }

    @Test
    void groupDescendants_privateGroup() {
        final Flux<HttpResponse<List<GitlabGroup>>> groups = client.groupDescendants(PRIVATE_GROUP_ID, true, 10, 1);

        // GitLab may return either 404, an empty list, or no body when the group is private and no token is provided.
        try {
            final HttpResponse<List<GitlabGroup>> response = groups.blockFirst();
            if (response != null) {
                assertThat(response.getBody().orElse(List.of())).isEmpty();
            }
        } catch (HttpClientResponseException e) {
            assertThat(e.getStatus().getCode()).isEqualTo(404);
        }
    }

    @Test
    void groupDescendants_publicGroup() {
        final Flux<HttpResponse<List<GitlabGroup>>> groups = client.groupDescendants(PUBLIC_GROUP_ID, true, 10, 1);

        final Iterable<HttpResponse<List<GitlabGroup>>> iterable = groups.toIterable();
        assertThat(iterable).hasSize(1);
        final HttpResponse<List<GitlabGroup>> response = iterable.iterator().next();
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.getBody()).isNotEmpty();
        assertThat(response.getBody().get()).hasSize(3)
                                            .allSatisfy(group -> assertThat(group.getFullPath()).contains(PUBLIC_GROUP_NAME));
    }

    @Test
    void groupProjects_publicGroup() {
        final Flux<HttpResponse<List<GitlabProject>>> groups = client.groupProjects(PUBLIC_GROUP_ID, true, 10, 1);

        final Iterable<HttpResponse<List<GitlabProject>>> iterable = groups.toIterable();
        assertThat(iterable).hasSize(1);
        final HttpResponse<List<GitlabProject>> response = iterable.iterator().next();
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.getBody()).isNotEmpty();
        assertThat(response.getBody().get()).hasSize(1)
                                            .allSatisfy(project -> assertThat(project.getName()).isEqualTo("a-project"));
    }

    @Test
    void groupProjects_privateGroup() {
        final Flux<HttpResponse<List<GitlabProject>>> groups = client.groupProjects(PRIVATE_GROUP_ID, true, 10, 1);

        // GitLab may return either 404, an empty list, or no body when the group is private and no token is provided.
        try {
            final HttpResponse<List<GitlabProject>> response = groups.blockFirst();
            if (response != null) {
                assertThat(response.getBody().orElse(List.of())).isEmpty();
            }
        } catch (HttpClientResponseException e) {
            assertThat(e.getStatus().getCode()).isEqualTo(404);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {USERNAME, USER_ID})
    void userProjects_publicProjects(String usernameOrId) {
        final Flux<HttpResponse<List<GitlabProject>>> projects = client.userProjects(usernameOrId, 10, 1);

        final HttpResponse<List<GitlabProject>> response = projects.blockFirst();
        assertThat(response).isNotNull();
        assertThat(response.getStatus().getCode()).isEqualTo(HttpStatus.OK.getCode());
        assertThat(response.getBody()).isNotEmpty();
        assertThat(response.getBody().get())
                .isNotEmpty()
                .allSatisfy(project -> assertThat(project.getPathWithNamespace()).startsWith(USER_NAMESPACE_PREFIX));
    }

    @Test
    void getVersion() {
        final HttpClientResponseException responseException = assertThrows(
                HttpClientResponseException.class,
                () -> client.version()
        );

        assertThat(responseException.getStatus().getCode()).isEqualTo(401);
    }
}
