package devex;

import devex.git.GitCloneProtocol;
import devex.git.GitCloneResults;
import devex.git.GitRepository;
import devex.git.GitService;
import devex.gitlab.GitlabGroup;
import devex.gitlab.GitlabGroupSearchMode;
import devex.gitlab.GitlabProject;
import devex.gitlab.GitlabService;
import io.micronaut.context.annotation.Value;
import reactor.core.publisher.Flux;
import io.vavr.Tuple;
import io.vavr.Tuple2;
import io.vavr.control.Either;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.Git;
import picocli.CommandLine;
import picocli.CommandLine.Command;

import jakarta.inject.Inject;

@Slf4j
@Command(
        name = "clone",
        aliases = "cl",
        header = {
                "Clone an entire GitLab group with all sub-groups and repositories.",
                "When no group matches, clone all repositories of the GitLab user with that username or id, whatever the search mode.",
                "While cloning initialize project git sub-modules if option @|bold,underline -r|@ is provided.",
                "When a project is already cloned, tries to initialize git sub-modules if option @|bold,underline -r|@ is provided."
        }
)
public class GitlabCloneCommand implements Runnable {

    @CommandLine.Option(
            order = 0,
            names = {"-r", "--recurse-submodules"},
            description = "Initialize project submodules. If projects are already cloned try and initialize sub-modules anyway.",
            defaultValue = "false"
    )
    private boolean recurseSubmodules;

    @CommandLine.Option(
            order = 1,
            names = {"-c", "--clone-protocol"},
            description = "Chose the transport protocol used clone the project repositories. Valid values: ${COMPLETION-CANDIDATES}.",
            defaultValue = "SSH",
            showDefaultValue = CommandLine.Help.Visibility.ALWAYS
    )
    private GitCloneProtocol cloneProtocol;

    @CommandLine.Option(
            order = 2,
            names = {"-m", "--search-mode"},
            description = "Chose how the group is searched for. Groups can be searched by name or full path. When no group matches, a user is searched for by username or id. Valid values: ${COMPLETION-CANDIDATES}.",
            defaultValue = "NAME",
            showDefaultValue = CommandLine.Help.Visibility.ALWAYS
    )
    private GitlabGroupSearchMode searchMode;

    @CommandLine.Parameters(
            index = "0",
            paramLabel = "GROUP",
            description = "The GitLab group (or user) to clone."
    )
    private String gitlabGroup;

    @CommandLine.Parameters(
            index = "1",
            paramLabel = "PATH",
            description = "The local path where to create the group clone.",
            defaultValue = ".",
            showDefaultValue = CommandLine.Help.Visibility.ALWAYS
    )
    private String localPath;

    @Inject
    GitlabService gitlabService;
    @Inject
    GitService gitService;
    @Value("${gitlab.token:}")
    String token;

    @Override
    public void run() {
        configureGitService();
        cloneGroup();
    }

    private void configureGitService() {
        gitService.setCloneProtocol(cloneProtocol);
        if (cloneProtocol == GitCloneProtocol.HTTPS) {
            gitService.setHttpsPassword(token);
        }
    }

    private void cloneGroup() {
        log.info("Cloning group '{}'", gitlabGroup);

        final Either<String, GitlabGroup> maybeGroup = gitlabService.findGroupBy(gitlabGroup, searchMode);
        if (maybeGroup.isRight()) {
            final GitlabGroup group = maybeGroup.get();
            log.debug("Found group = {}", group);
            cloneProjects(gitlabService.getGitlabGroupProjects(group));
            return;
        }

        log.info("Could not find group '{}': {}", gitlabGroup, maybeGroup.getLeft());

        // A user's namespace is not a group: fall back to looking for a user instead.
        final Either<String, Flux<GitlabProject>> maybeUserProjects = gitlabService.findUserProjects(gitlabGroup);
        if (maybeUserProjects.isLeft()) {
            log.info("Could not find user '{}': {}", gitlabGroup, maybeUserProjects.getLeft());
            return;
        }

        log.info("Cloning projects of user '{}'", gitlabGroup);
        cloneProjects(maybeUserProjects.get());
    }

    private void cloneProjects(Flux<GitlabProject> projects) {
        final Flux<Tuple2<GitlabProject, Either<Throwable, Git>>> clonedProjects =
                projects.map(project -> Tuple.of(project, buildGitRepository(project)))
                        .map(tuple -> tuple.map2(
                                        repository -> recurseSubmodules
                                                ? gitService.cloneOrInitSubmodules(repository, localPath)
                                                : gitService.clone(repository, localPath)
                                )
                        );

        clonedProjects.toIterable()
                      .forEach(tuple -> {
                          final GitlabProject project = tuple._1;
                          final Either<Throwable, Git> gitRepoOrError = tuple._2;
                          GitCloneResults.log(log, gitRepoOrError,
                                  () -> String.format("Project '%s' updated.", project.getNameWithNamespace()));
                      });

        log.info("All done.");
    }

    private GitRepository buildGitRepository(GitlabProject project) {
        return GitRepository.builder()
                            .name(project.getNameWithNamespace())
                            .path(project.getPathWithNamespace())
                            .cloneUrlSsh(project.getSshUrlToRepo())
                            .cloneUrlHttps(project.getHttpUrlToRepo())
                            .build();
    }
}
