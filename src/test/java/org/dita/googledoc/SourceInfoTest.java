package org.dita.googledoc;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SourceInfoTest {

    @Test
    void webUrl_handlesCommonRemoteForms() {
        assertEquals("https://gitlab.example.com/docs/guide",
            SourceInfo.webUrl("git@gitlab.example.com:docs/guide.git"));
        assertEquals("https://github.com/o/r", SourceInfo.webUrl("git@github.com:o/r"));
        assertEquals("https://gitlab.example.com/group/sub/repo",
            SourceInfo.webUrl("ssh://git@gitlab.example.com:2222/group/sub/repo.git"));
        assertEquals("https://github.com/o/r", SourceInfo.webUrl("https://github.com/o/r.git/"));
        assertEquals("http://git.internal/o/r", SourceInfo.webUrl("http://git.internal/o/r"));
        assertNull(SourceInfo.webUrl("/srv/git/repo.git"));
        assertNull(SourceInfo.webUrl(""));
        assertNull(SourceInfo.webUrl(null));
    }

    @Test
    void webUrl_dropsCredentials() {
        String url = SourceInfo.webUrl("https://oauth2:glpat-secret@gitlab.example.com/docs/guide.git");
        assertEquals("https://gitlab.example.com/docs/guide", url);
        assertFalse(url.contains("secret"));
    }

    @Test
    void urls_matchTheHost(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("a.dita"), "");
        Path root = dir.toRealPath();
        var github = new SourceInfo(dir, new SourceInfo.Git(root, "abc123", "main",
            "https://github.com/o/r", Set.of()), null);
        var gitlab = new SourceInfo(dir, new SourceInfo.Git(root, "abc123", "main",
            "https://gitlab.example.com/o/r", Set.of()), null);
        var custom = new SourceInfo(dir, new SourceInfo.Git(root, "abc123", "main", null, Set.of()),
            "https://git.example.com/view?rev={commit}&file={path}");

        assertEquals("https://github.com/o/r/blob/abc123/a.dita", github.fileUrl(file));
        assertEquals("https://github.com/o/r/commit/abc123", github.commitUrl());
        assertEquals("https://gitlab.example.com/o/r/-/blob/abc123/a.dita", gitlab.fileUrl(file));
        assertEquals("https://gitlab.example.com/o/r/-/commit/abc123", gitlab.commitUrl());
        assertEquals("https://git.example.com/view?rev=abc123&file=a.dita", custom.fileUrl(file));
        assertNull(custom.commitUrl());
    }

    @Test
    void withoutGit_pathsAreRelativeToTheInputAndNothingLinks(@TempDir Path dir) throws Exception {
        Path file = Files.writeString(Files.createDirectories(dir.resolve("topics")).resolve("a.dita"), "");
        var info = new SourceInfo(dir, null, null);
        assertFalse(info.hasGit());
        assertEquals("topics/a.dita", info.displayPath(file));
        assertNull(info.fileUrl(file));
        assertNull(info.commitUrl());
        assertFalse(info.isDirty(file));
    }

    @Test
    void detect_readsARealRepository(@TempDir Path dir) throws Exception {
        Assumptions.assumeTrue(run(dir, "git", "--version"), "git is not installed");
        Path repo = Files.createDirectories(dir.resolve("repo"));
        assertTrue(run(repo, "git", "init", "-q", "-b", "main"));
        assertTrue(run(repo, "git", "remote", "add", "origin", "git@gitlab.example.com:docs/guide.git"));
        Path docs = Files.createDirectories(repo.resolve("docs"));
        Path clean = Files.writeString(docs.resolve("clean.dita"), "<topic/>");
        Path changed = Files.writeString(docs.resolve("changed.dita"), "<topic/>");
        assertTrue(run(repo, "git", "add", "."));
        assertTrue(run(repo, "git", "-c", "user.name=t", "-c", "user.email=t@example.com",
            "-c", "commit.gpgsign=false", "commit", "-q", "-m", "init"));
        Path untracked = Files.writeString(docs.resolve("new.dita"), "<topic/>");

        SourceInfo untrackedOnly = SourceInfo.detect("git", docs, null);
        assertTrue(untrackedOnly.isDirty(untracked), "an uncommitted topic is flagged");
        assertFalse(untrackedOnly.isDirty(), "untracked files don't make the build dirty");

        Files.writeString(changed, "<topic>changed</topic>");
        SourceInfo info = SourceInfo.detect("git", docs, null);

        assertTrue(info.hasGit());
        assertEquals(40, info.commit().length());
        assertEquals(info.commit().substring(0, 7), info.shortCommit());
        assertEquals("main", info.branch());
        assertEquals("docs/clean.dita", info.displayPath(clean));
        assertEquals("https://gitlab.example.com/docs/guide/-/blob/" + info.commit()
            + "/docs/clean.dita", info.fileUrl(clean));
        assertFalse(info.isDirty(clean));
        assertTrue(info.isDirty(changed));
        assertTrue(info.isDirty(untracked));
        assertTrue(info.isDirty());
    }

    @Test
    void detect_outsideARepositoryHasNoGit(@TempDir Path dir) {
        SourceInfo info = SourceInfo.detect("git", dir, null);
        assertFalse(info.hasGit());
        assertNull(info.commit());
        SourceInfo noGit = SourceInfo.detect(dir.resolve("no-git").toString(), dir, null);
        assertFalse(noGit.hasGit());
    }

    private static boolean run(Path dir, String... command) {
        try {
            List<String> cmd = new ArrayList<>(List.of(command));
            Process p = new ProcessBuilder(cmd).directory(dir.toFile())
                .redirectErrorStream(true).start();
            p.getInputStream().readAllBytes();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
