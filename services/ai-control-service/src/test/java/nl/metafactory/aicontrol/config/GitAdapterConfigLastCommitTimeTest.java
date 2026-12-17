package nl.metafactory.aicontrol.config;

import nl.metafactory.aicontrol.service.GitWorkspaceOperations;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** The JGit adapter's last-commit lookup, against a real repository on disk. */
class GitAdapterConfigLastCommitTimeTest {

    private final GitWorkspaceOperations ops = new GitAdapterConfig().gitWorkspaceOperations();

    @Test
    void returnsTheTimeOfTheLatestCommitThatTouchedThePath(@TempDir Path repo) throws Exception {
        Instant first = Instant.parse("2026-12-01T10:00:00Z");
        Instant second = Instant.parse("2026-12-08T09:15:00Z");
        Instant unrelated = Instant.parse("2026-12-10T12:00:00Z");
        try (var git = Git.init().setDirectory(repo.toFile()).call()) {
            Path spec = repo.resolve("specs/001-feature/spec.md");
            Files.createDirectories(spec.getParent());
            commit(git, spec, "v1", first);
            commit(git, spec, "v2", second);
            commit(git, repo.resolve("README.md"), "readme", unrelated);
        }

        assertThat(ops.lastCommitTime(repo, "specs/001-feature/spec.md")).contains(second);
    }

    @Test
    void isEmptyForAPathWithoutCommits(@TempDir Path repo) throws Exception {
        try (var git = Git.init().setDirectory(repo.toFile()).call()) {
            commit(git, repo.resolve("README.md"), "readme", Instant.parse("2026-12-01T10:00:00Z"));
        }

        assertThat(ops.lastCommitTime(repo, "specs/missing.md")).isEmpty();
    }

    private static void commit(Git git, Path file, String content, Instant when) throws Exception {
        Files.writeString(file, content);
        git.add().addFilepattern(".").call();
        var ident = new PersonIdent(new PersonIdent("Test", "test@example.com"), when, ZoneOffset.UTC);
        git.commit().setMessage(content).setAuthor(ident).setCommitter(ident).call();
    }
}
