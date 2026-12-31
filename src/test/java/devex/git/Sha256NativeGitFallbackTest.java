package devex.git;

import devex.TestBase;
import io.vavr.control.Either;
import org.assertj.vavr.api.VavrAssertions;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Covers cloning repositories that use the SHA-256 object format, through {@link GitService}.
 * Goes away together with {@link Sha256NativeGitFallback}.
 */
class Sha256NativeGitFallbackTest extends TestBase {

    private static final String REPOSITORY_NAME = "some-group / a-project";
    private static final String REPOSITORY_PATH = "some-group/a-project";
    private static final String TRACKED_FILE = "README.md";
    private static final String SHA1_OBJECT_FORMAT = "sha1";
    private static final String FILE_URL_PREFIX = "file://";
    private static final String READ_ONLY_DIRECTORY = "read-only";

    @TempDir
    File originDirectory;
    @TempDir
    File cloneDirectory;
    private GitService gitService;

    @BeforeEach
    void setUp() {
        gitService = new GitService();
        gitService.setCloneProtocol(GitCloneProtocol.HTTPS);
    }

    @Test
    void clone_sha256Repository_isClonedWithGitExecutable() throws Exception {
        final GitRepository repository = aRepositoryWithObjectFormat(Sha256NativeGitFallback.SHA256_OBJECT_FORMAT);

        final Either<Throwable, Git> result = gitService.clone(repository, cloneDirectory.getPath());

        VavrAssertions.assertThat(result).isRight();
        assertThat(new File(cloneDirectory, REPOSITORY_PATH)).isDirectoryContaining("glob:**/" + TRACKED_FILE);
        assertThat(objectFormatOf(result.get())).isEqualTo(Sha256NativeGitFallback.SHA256_OBJECT_FORMAT);
    }

    @Test
    void clone_sha256Repository_intoRelativeDirectory_isClonedThere() throws Exception {
        final GitRepository repository = aRepositoryWithObjectFormat(Sha256NativeGitFallback.SHA256_OBJECT_FORMAT);
        final String relativeCloneDirectory = Path.of("").toAbsolutePath().relativize(cloneDirectory.toPath().toRealPath()).toString();

        final Either<Throwable, Git> result = gitService.clone(repository, relativeCloneDirectory);

        VavrAssertions.assertThat(result).isRight();
        assertThat(new File(cloneDirectory, REPOSITORY_PATH)).isDirectoryContaining("glob:**/" + TRACKED_FILE);
    }

    @Test
    void clone_sha256Repository_gitExecutableFails_reportsItsFailure() throws Exception {
        final GitRepository repository = aRepositoryWithObjectFormat(Sha256NativeGitFallback.SHA256_OBJECT_FORMAT);
        final File readOnlyDirectory = new File(cloneDirectory, READ_ONLY_DIRECTORY);
        assertThat(readOnlyDirectory.mkdir() && readOnlyDirectory.setWritable(false)).as("a read-only clone directory is set up").isTrue();

        final Either<Throwable, Git> result;
        try {
            result = gitService.clone(repository, readOnlyDirectory.getPath());
        } finally {
            assertThat(readOnlyDirectory.setWritable(true)).as("the clone directory is writable again for clean up").isTrue();
        }

        VavrAssertions.assertThat(result).isLeft();
        assertThat(result.getLeft()).isInstanceOf(IOException.class)
                                    .hasMessageContaining(Sha256NativeGitFallback.GIT_EXECUTABLE);
        assertThat(result.getLeft().getSuppressed()).as("the JGit failure that led to the fallback is kept").isNotEmpty();
    }

    @Test
    void clone_sha256RepositoryAlreadyCloned_returnsRepositoryAlreadyClonedException() throws Exception {
        final GitRepository repository = aRepositoryWithObjectFormat(Sha256NativeGitFallback.SHA256_OBJECT_FORMAT);
        gitService.clone(repository, cloneDirectory.getPath());

        final Either<Throwable, Git> result = gitService.clone(repository, cloneDirectory.getPath());

        VavrAssertions.assertThat(result).isLeft();
        assertThat(result.getLeft()).isInstanceOf(RepositoryAlreadyClonedException.class);
    }

    @Test
    void cloneOrInitSubmodules_sha256RepositoryAlreadyCloned_initializesSubmodulesWithGitExecutable() throws Exception {
        final GitRepository repository = aRepositoryWithObjectFormat(Sha256NativeGitFallback.SHA256_OBJECT_FORMAT);
        gitService.clone(repository, cloneDirectory.getPath());

        final Either<Throwable, Git> result = gitService.cloneOrInitSubmodules(repository, cloneDirectory.getPath());

        VavrAssertions.assertThat(result).isRight();
    }

    @Test
    void clone_sha1Repository_isClonedWithJGit() throws Exception {
        final GitRepository repository = aRepositoryWithObjectFormat(SHA1_OBJECT_FORMAT);

        final Either<Throwable, Git> result = gitService.clone(repository, cloneDirectory.getPath());

        VavrAssertions.assertThat(result).isRight();
        assertThat(objectFormatOf(result.get())).isNotEqualTo(Sha256NativeGitFallback.SHA256_OBJECT_FORMAT);
    }

    @Test
    void clone_remoteDoesNotExist_keepsJGitFailure() {
        final GitRepository repository = aRepositoryAt(new File(originDirectory, "missing"));

        final Either<Throwable, Git> result = gitService.clone(repository, cloneDirectory.getPath());

        VavrAssertions.assertThat(result).isLeft();
        assertThat(result.getLeft()).isInstanceOf(org.eclipse.jgit.api.errors.GitAPIException.class);
        assertThat(new File(cloneDirectory, REPOSITORY_PATH)).doesNotExist();
    }

    private GitRepository aRepositoryWithObjectFormat(String objectFormat) throws Exception {
        git("init", "--quiet", "--object-format=" + objectFormat, "--initial-branch=main");
        Files.writeString(new File(originDirectory, TRACKED_FILE).toPath(), REPOSITORY_NAME);
        git("add", TRACKED_FILE);
        git("-c", "user.name=devex", "-c", "user.email=devex@example.invalid", "commit", "--quiet", "--no-gpg-sign", "-m", "Initial commit");
        return aRepositoryAt(originDirectory);
    }

    private GitRepository aRepositoryAt(File origin) {
        return GitRepository.builder()
                            .name(REPOSITORY_NAME)
                            .path(REPOSITORY_PATH)
                            .cloneUrlHttps(FILE_URL_PREFIX + origin.getAbsolutePath())
                            .build();
    }

    private String objectFormatOf(Git git) {
        return String.valueOf(git.getRepository().getConfig().getString("extensions", null, "objectformat"));
    }

    private void git(String... arguments) throws IOException, InterruptedException {
        final List<String> command = new java.util.ArrayList<>(List.of(Sha256NativeGitFallback.GIT_EXECUTABLE));
        command.addAll(List.of(arguments));
        final Process process = new ProcessBuilder(command).directory(originDirectory).inheritIO().start();
        assertThat(process.waitFor(1, TimeUnit.MINUTES)).as("git %s finishes in time", List.of(arguments)).isTrue();
        assertThat(process.exitValue()).as("exit code of git %s", List.of(arguments)).isZero();
    }
}
