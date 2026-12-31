package devex.git;

import io.vavr.control.Try;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.jgit.api.Git;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * TEMPORARY: clones repositories that use Git's SHA-256 object format with the {@code git} executable,
 * because JGit cannot talk to them (it fails with "Short read of block" while listing the remote's refs).
 * <p>
 * Everything about this workaround lives in this class. To remove it once JGit supports SHA-256:
 * delete this class and its test, and delete the three lines marked "SHA-256 fallback" in {@link GitService}.
 */
@Slf4j
class Sha256NativeGitFallback {

    static final String GIT_EXECUTABLE = "git";
    static final String SHA256_OBJECT_FORMAT = "sha256";

    private static final Pattern SHA256_OBJECT_ID = Pattern.compile("^[0-9a-f]{64}\\s.*");
    private static final long LS_REMOTE_TIMEOUT_MINUTES = 2;
    private static final long CLONE_TIMEOUT_MINUTES = 60;

    /**
     * Clones with the git executable when JGit failed because the remote uses SHA-256.
     *
     * @return the cloned repository, the JGit failure when this fallback does not apply, or git's own failure
     */
    Try<Git> clone(Throwable jgitFailure, GitRepository repository, String cloneDirectory, GitCloneProtocol cloneProtocol,
                   String httpsPassword, boolean cloneSubmodules) {
        final String url = cloneUrl(repository, cloneProtocol);
        final File directory = cloneTarget(repository, cloneDirectory);
        // Cloning into something that is already there fails with git too, so don't spend a remote call on it.
        if (directory.exists() || !remoteUsesSha256(url, httpsPassword)) {
            return Try.failure(jgitFailure);
        }
        log.debug("Remote '{}' uses the SHA-256 object format, cloning it with the git executable instead of JGit", url);
        final List<String> command = new ArrayList<>(List.of(GIT_EXECUTABLE, "clone", "--no-tags", "--single-branch"));
        if (cloneSubmodules) {
            command.add("--recurse-submodules");
        }
        // The path is made absolute so that it means the same to git as it does to this process.
        command.addAll(List.of("--", url, directory.getAbsolutePath()));
        return Try.of(() -> run(command, null, url, httpsPassword, CLONE_TIMEOUT_MINUTES))
                  .mapTry(output -> Git.open(directory))
                  .recoverWith(nativeFailure -> Try.failure(withCause(nativeFailure, jgitFailure)));
    }

    /**
     * Initializes submodules with the git executable when JGit failed on a clone that uses SHA-256.
     *
     * @return the repository, the JGit failure when this fallback does not apply, or git's own failure
     */
    Try<Git> initSubmodules(Throwable jgitFailure, GitRepository repository, String cloneDirectory, GitCloneProtocol cloneProtocol,
                            String httpsPassword) {
        final String url = cloneUrl(repository, cloneProtocol);
        final File directory = cloneTarget(repository, cloneDirectory);
        if (!cloneUsesSha256(directory)) {
            return Try.failure(jgitFailure);
        }
        log.debug("Clone at '{}' uses the SHA-256 object format, initializing its submodules with the git executable instead of JGit", directory);
        final List<String> command = List.of(GIT_EXECUTABLE, "submodule", "update", "--init", "--recursive");
        return Try.of(() -> run(command, directory.getAbsoluteFile(), url, httpsPassword, CLONE_TIMEOUT_MINUTES))
                  .mapTry(output -> Git.open(directory))
                  .recoverWith(nativeFailure -> Try.failure(withCause(nativeFailure, jgitFailure)));
    }

    // Once git was tried, its failure is the one worth reporting; the JGit failure that led here is kept with it.
    private Throwable withCause(Throwable nativeFailure, Throwable jgitFailure) {
        nativeFailure.addSuppressed(jgitFailure);
        return nativeFailure;
    }

    private String cloneUrl(GitRepository repository, GitCloneProtocol cloneProtocol) {
        return cloneProtocol == GitCloneProtocol.HTTPS ? repository.getCloneUrlHttps() : repository.getCloneUrlSsh();
    }

    private File cloneTarget(GitRepository repository, String cloneDirectory) {
        return new File(cloneDirectory, repository.getPath());
    }

    private boolean remoteUsesSha256(String url, String httpsPassword) {
        // The object ids git prints for the remote's refs are 64 hex characters long for SHA-256 (40 for SHA-1).
        return Try.of(() -> run(List.of(GIT_EXECUTABLE, "ls-remote", "--", url, "HEAD"), null, url, httpsPassword, LS_REMOTE_TIMEOUT_MINUTES))
                  .onFailure(t -> log.debug("Could not ask the git executable about remote '{}': {}", url, t.getMessage()))
                  .map(output -> output.lines().anyMatch(line -> SHA256_OBJECT_ID.matcher(line).matches()))
                  .getOrElse(false);
    }

    private boolean cloneUsesSha256(File directory) {
        return Try.withResources(() -> Git.open(directory))
                  .of(git -> SHA256_OBJECT_FORMAT.equalsIgnoreCase(
                          git.getRepository().getConfig().getString("extensions", null, "objectformat")))
                  .getOrElse(false);
    }

    private String run(List<String> command, File workingDirectory, String url, String httpsPassword, long timeoutMinutes) throws IOException, InterruptedException {
        final Path output = Files.createTempFile("devex-git", ".log");
        try {
            final ProcessBuilder builder = new ProcessBuilder(command)
                    .directory(workingDirectory)
                    .redirectErrorStream(true)
                    .redirectOutput(output.toFile());
            // Never wait on a terminal for credentials: the token, when there is one, is passed below.
            builder.environment().put("GIT_TERMINAL_PROMPT", "0");
            builder.environment().putAll(httpsCredentials(url, httpsPassword));
            final Process process = builder.start();
            process.getOutputStream().close();
            if (!process.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new IOException(String.format("'%s %s' did not finish within %d minutes", GIT_EXECUTABLE, command.get(1), timeoutMinutes));
            }
            final String text = Files.readString(output, StandardCharsets.UTF_8);
            if (process.exitValue() != 0) {
                throw new IOException(String.format("'%s %s' failed with exit code %d: %s", GIT_EXECUTABLE, command.get(1), process.exitValue(), text.strip()));
            }
            return text;
        } finally {
            Files.deleteIfExists(output);
        }
    }

    // Hands the token to git through its environment, scoped to the remote's host, so that it shows up neither
    // in the process arguments nor in the clone's configuration.
    private Map<String, String> httpsCredentials(String url, String httpsPassword) {
        if (httpsPassword == null || httpsPassword.isBlank() || !url.startsWith("https://")) {
            return Map.of();
        }
        final String host = URI.create(url).getAuthority();
        final String credentials = Base64.getEncoder().encodeToString(
                (GitService.HTTPS_USERNAME + ":" + httpsPassword).getBytes(StandardCharsets.UTF_8));
        return Map.of(
                "GIT_CONFIG_COUNT", "1",
                "GIT_CONFIG_KEY_0", "http.https://" + host + "/.extraHeader",
                "GIT_CONFIG_VALUE_0", "Authorization: Basic " + credentials);
    }
}
