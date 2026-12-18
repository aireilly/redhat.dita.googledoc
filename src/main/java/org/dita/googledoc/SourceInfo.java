package org.dita.googledoc;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where the DITA source came from: the Git commit and branch, a web URL for each source
 * file, and which files have uncommitted changes. Without a Git repository, paths are
 * relative to the input's directory and nothing links.
 */
public final class SourceInfo {

    /** What {@code git} reports for the repository that holds the input. */
    record Git(Path root, String commit, String branch, String webUrl, Set<String> dirty,
               boolean trackedChanges) {

        Git(Path root, String commit, String branch, String webUrl, Set<String> dirty) {
            this(root, commit, branch, webUrl, dirty, !dirty.isEmpty());
        }
    }

    private static final Pattern SCP_REMOTE =
        Pattern.compile("^(?:[^@/]+@)?([^:/]+):(?!//)(.+)$");
    private static final Pattern URL_REMOTE =
        Pattern.compile("^(ssh|git|https?)://(?:[^@/]+@)?([^/:]+)(?::\\d+)?/(.+)$");

    private final Path baseDir;
    private final Git git;
    private final String urlTemplate;

    SourceInfo(Path baseDir, Git git, String urlTemplate) {
        this.baseDir = baseDir;
        this.git = git;
        this.urlTemplate = urlTemplate == null || urlTemplate.isBlank() ? null : urlTemplate;
    }

    /**
     * Asks {@code git} about the repository that holds {@code dir}. {@code urlTemplate}
     * overrides the derived file URL, with {@code {commit}} and {@code {path}} placeholders.
     */
    public static SourceInfo detect(String gitExe, Path dir, String urlTemplate) {
        return new SourceInfo(dir, readGit(gitExe, dir), urlTemplate);
    }

    private static Git readGit(String gitExe, Path dir) {
        String root = git(gitExe, dir, "rev-parse", "--show-toplevel");
        String commit = git(gitExe, dir, "rev-parse", "HEAD");
        if (root == null || commit == null) return null;
        String branch = git(gitExe, dir, "rev-parse", "--abbrev-ref", "HEAD");
        if ("HEAD".equals(branch)) branch = null;

        String remote = git(gitExe, dir, "remote", "get-url", "origin");
        if (remote == null) {
            String remotes = git(gitExe, dir, "remote");
            if (remotes != null && !remotes.isEmpty()) {
                remote = git(gitExe, dir, "remote", "get-url", remotes.lines().findFirst().get());
            }
        }

        Set<String> dirty = new HashSet<>();
        boolean trackedChanges = false;
        String status = git(gitExe, dir, "status", "--porcelain=v1", "-z", "--untracked-files=all");
        if (status != null) {
            String[] entries = status.split("\0");
            for (int i = 0; i < entries.length; i++) {
                if (entries[i].length() < 4) continue;
                dirty.add(entries[i].substring(3));
                if (!entries[i].startsWith("??")) trackedChanges = true;
                // A rename or copy is followed by its original path.
                char x = entries[i].charAt(0);
                if (x == 'R' || x == 'C') i++;
            }
        }
        return new Git(realPath(Path.of(root)), commit, branch, webUrl(remote), dirty,
            trackedChanges);
    }

    /** Runs git in {@code dir} and returns its trimmed output, or null if it fails. */
    private static String git(String gitExe, Path dir, String... args) {
        List<String> command = new ArrayList<>(List.of(gitExe,
            // The container user does not own the mounted directory.
            "-c", "safe.directory=*", "-C", dir.toString()));
        command.addAll(List.of(args));
        try {
            Process process = new ProcessBuilder(command)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            byte[] out = process.getInputStream().readAllBytes();
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            if (process.exitValue() != 0) return null;
            String text = new String(out, StandardCharsets.UTF_8);
            return args[0].equals("status") ? text : text.strip();
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    /**
     * The browsable https URL of a remote, without any credentials, or null if the remote
     * is not a host URL. Handles {@code git@host:group/repo.git},
     * {@code ssh://git@host:22/group/repo.git}, and {@code https://user:token@host/group/repo}.
     */
    static String webUrl(String remote) {
        if (remote == null || remote.isBlank()) return null;
        String r = remote.strip().replaceFirst("/+$", "").replaceFirst("\\.git$", "");
        Matcher url = URL_REMOTE.matcher(r);
        if (url.matches()) {
            String scheme = url.group(1).equals("http") ? "http" : "https";
            return scheme + "://" + url.group(2) + "/" + url.group(3);
        }
        if (!r.contains("://")) {
            Matcher scp = SCP_REMOTE.matcher(r);
            if (scp.matches()) return "https://" + scp.group(1) + "/" + scp.group(2);
        }
        return null;
    }

    public boolean hasGit() {
        return git != null;
    }

    public String commit() {
        return git == null ? null : git.commit();
    }

    public String shortCommit() {
        return git == null ? null : git.commit().substring(0, Math.min(7, git.commit().length()));
    }

    public String branch() {
        return git == null ? null : git.branch();
    }

    /**
     * True if any tracked file in the repository has uncommitted changes. Untracked files
     * don't count: they include files that a global gitignore hides on the host but not in
     * the container. An untracked source file still shows in {@link #isDirty(Path)}.
     */
    public boolean isDirty() {
        return git != null && git.trackedChanges();
    }

    /** True if this source file has uncommitted changes or is not committed at all. */
    public boolean isDirty(Path source) {
        return git != null && git.dirty().contains(displayPath(source));
    }

    /** The source path relative to the repository root, or to the input's directory. */
    public String displayPath(Path source) {
        Path base = git != null ? git.root() : realPath(baseDir);
        return base.relativize(realPath(source)).toString().replace('\\', '/');
    }

    /** A web link to the source file at this commit, or null if there is none. */
    public String fileUrl(Path source) {
        if (git == null) return null;
        String path = encodePath(displayPath(source));
        if (path.startsWith("..")) return null;
        if (urlTemplate != null) {
            return urlTemplate.replace("{commit}", git.commit()).replace("{path}", path);
        }
        if (git.webUrl() == null) return null;
        return git.webUrl() + (isGitHub() ? "/blob/" : "/-/blob/") + git.commit() + "/" + path;
    }

    /** A web link to the commit, or null if there is none. */
    public String commitUrl() {
        if (git == null || git.webUrl() == null) return null;
        return git.webUrl() + (isGitHub() ? "/commit/" : "/-/commit/") + git.commit();
    }

    private boolean isGitHub() {
        return git.webUrl().toLowerCase(Locale.ROOT).matches("https?://(www\\.)?github\\.com/.*");
    }

    private static String encodePath(String path) {
        List<String> segments = new ArrayList<>();
        for (String segment : path.split("/")) {
            segments.add(URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return String.join("/", segments);
    }

    private static Path realPath(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            return path.toAbsolutePath().normalize();
        }
    }
}
