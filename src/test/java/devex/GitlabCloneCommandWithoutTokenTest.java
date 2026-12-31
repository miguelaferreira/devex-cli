package devex;

import ch.qos.logback.core.joran.spi.JoranException;
import devex.gitlab.GitlabGroupSearchMode;
import io.micronaut.context.ApplicationContext;
import org.assertj.core.api.AbstractStringAssert;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.ByteArrayOutputStream;
import java.io.File;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("ssh-integration")
@EnabledIfEnvironmentVariable(named = "DEVEX_SSH_INTEGRATION_TESTS", matches = "true",
        disabledReason = "Clone tests use the SSH protocol; set DEVEX_SSH_INTEGRATION_TESTS=true to run.")
public class GitlabCloneCommandWithoutTokenTest extends GitlabCloneCommandBase {

    @TempDir
    File cloneDirectory;

    @BeforeAll
    static void beforeAll() throws JoranException {
        // Need to do this because configuration is static and loaded once per JVM,
        // if the full logs test runs before this one the full log configuration
        // remains active.
        LoggingConfiguration.loadLogsConfig();
    }

    @Test
    public void run_publicGroup_withRecursion_verbose() {
        ByteArrayOutputStream baos = redirectOutput();

        try (ApplicationContext ctx = buildApplicationContext(NO_TOKEN_CONTEXT_PROPERTIES)) {
            String[] args = new String[]{"gitlab", "clone", "-v", "-r", PUBLIC_GROUP_NAME, cloneDirectory.toPath().toString()};
            DevexCommand.execute(ctx, args);

            assertLogsDebug(baos.toString(), PUBLIC_GROUP_NAME, PUBLIC_GROUP_NAME)
                    .contains(String.format("Looking for group named: %s", PUBLIC_GROUP_NAME));
            assertCloneContentsPublicGroup(cloneDirectory, true);
        }
    }

    @Test
    public void run_publicSubGroupByPath_withRecursion_verbose() {
        ByteArrayOutputStream baos = redirectOutput();

        try (ApplicationContext ctx = buildApplicationContext(NO_TOKEN_CONTEXT_PROPERTIES)) {
            String[] args = new String[]{"gitlab", "clone", "-v", "-r", "-m", "full_path", PUBLIC_SUB_GROUP_FULL_PATH, cloneDirectory
                    .toPath().toString()};
            DevexCommand.execute(ctx, args);

            assertLogsDebug(baos.toString(), PUBLIC_SUB_GROUP_FULL_PATH, PUBLIC_SUB_GROUP_FULL_PATH)
                    .contains(String.format("Looking for group with full path: %s", PUBLIC_SUB_GROUP_FULL_PATH));
            assertCloneContentsPublicSubGroup(cloneDirectory);
        }
    }

    @Test
    public void run_publicGroupById_withRecursion_verbose() {
        ByteArrayOutputStream baos = redirectOutput();

        try (ApplicationContext ctx = buildApplicationContext(NO_TOKEN_CONTEXT_PROPERTIES)) {
            String[] args = new String[]{"gitlab", "clone", "-v", "-r", "-m", "id", PUBLIC_GROUP_ID, cloneDirectory.toPath().toString()};
            DevexCommand.execute(ctx, args);

            assertLogsDebug(baos.toString(), PUBLIC_GROUP_ID, PUBLIC_GROUP_NAME)
                    .contains(String.format("Looking for group identified by: %s", PUBLIC_GROUP_ID));
            assertCloneContentsPublicGroup(cloneDirectory, true);
        }
    }

    // Searching by name is left out: without a token gitlab.com takes 10+ seconds to answer each of the two
    // group searches that mode makes, which now and then runs into the client's read timeout. The fallback to
    // the user is the same code whatever the search mode.
    @ParameterizedTest
    @EnumSource(value = GitlabGroupSearchMode.class, names = {"FULL_PATH", "ID"})
    public void run_unknownGroup_fallsBackToUser_verbose(GitlabGroupSearchMode searchMode) {
        ByteArrayOutputStream baos = redirectOutput();

        try (ApplicationContext ctx = buildApplicationContext(NO_TOKEN_CONTEXT_PROPERTIES)) {
            String[] args = new String[]{"gitlab", "clone", "-v", "-m", searchMode.name(), UNKNOWN_GROUP_OR_USER, cloneDirectory.toPath().toString()};
            DevexCommand.execute(ctx, args);

            final AbstractStringAssert<?> testAssert = assertThat(baos.toString());
            assertLogsTraceWhenGroupNotFound(testAssert, UNKNOWN_GROUP_OR_USER);
            assertLogsTraceWhenUserNotFound(testAssert, UNKNOWN_GROUP_OR_USER);
            assertNotCloned(cloneDirectory);
        }
    }

    @Test
    public void run_privateGroup_withoutRecursion_veryVerbose() {
        ByteArrayOutputStream baos = redirectOutput();

        try (ApplicationContext ctx = buildApplicationContext(NO_TOKEN_CONTEXT_PROPERTIES)) {
            String[] args = new String[]{"gitlab", "clone", "-x", PRIVATE_GROUP_NAME, cloneDirectory.toPath().toString()};
            DevexCommand.execute(ctx, args);

            final AbstractStringAssert<?> testAssert = assertLogsTrace(baos.toString(), PRIVATE_GROUP_NAME);
            assertLogsTraceWhenGroupNotFound(testAssert, PRIVATE_GROUP_NAME);
            assertNotCloned(cloneDirectory);
        }
    }
}
