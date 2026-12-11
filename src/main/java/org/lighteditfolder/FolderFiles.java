package org.lighteditfolder;

import com.intellij.openapi.progress.ProgressManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Lists the files under a folder without building any IDE index.
 * Inside a git work tree it asks git (so .gitignore is honored); otherwise it walks the disk and skips common build/dependency folders.
 */
final class FolderFiles {
  private static final Set<String> SKIPPED_DIRS = Set.of(
    ".git", "node_modules", "dist", "build", "out", "target", ".next", ".turbo", ".gradle", ".idea", "coverage", ".cache");
  private static final int MAX_FILES = 200_000;
  private static final long GIT_TIMEOUT_SECONDS = 30;

  private FolderFiles() {
  }

  record Entry(String name, String rel, boolean dir, boolean ignored) {
    Entry(String name, String rel, boolean dir) { this(name, rel, dir, false); }
    @Override public String toString() { return name; }
  }

  /** One visible level for the tree's opt-in Git view. An unavailable Git worktree uses the ordinary listing. */
  static @Nullable List<Entry> children(Path root, String parent) throws IOException {
    Path directory = root.resolve(parent);
    if (!parent.isEmpty() && (!directory.toRealPath().equals(root.toRealPath().resolve(parent)) ||
        Files.exists(directory.resolve(".git"), LinkOption.NOFOLLOW_LINKS))) return List.of();
    var entries = new ArrayList<Entry>();
    var paths = new ArrayList<String>();
    try (var children = Files.newDirectoryStream(directory)) {
      for (Path file : children) {
        ProgressManager.checkCanceled();
        String name = file.getFileName().toString();
        if (name.equalsIgnoreCase(".git")) continue;
        boolean dir = Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS);
        if (!dir && !Files.isRegularFile(file)) continue;
        String rel = parent.isEmpty() ? name : parent + "/" + name;
        entries.add(new Entry(name, rel, dir));
        paths.add("./" + rel); // Also handles leading dashes and pathspec magic in a filename.
      }
    } catch (DirectoryIteratorException e) { throw e.getCause(); }
    var ignored = gitPaths(root, List.of("check-ignore", "--stdin", "-z"), paths);
    if (ignored == null) return null;
    var matches = new HashSet<>(ignored);
    entries.replaceAll(e -> matches.contains("./" + e.rel()) ? new Entry(e.name(), e.rel(), e.dir(), true) : e);
    entries.sort(Comparator.comparing((Entry e) -> !e.dir()).thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER));
    return entries;
  }

  /** Paths relative to {@code root}, '/'-separated and sorted. */
  static @NotNull List<String> list(@NotNull Path root) throws IOException {
    return list(root, false);
  }

  /** The tree also needs real directories, including directories Git cannot track. Directory paths end in '/'. */
  static @NotNull List<String> list(@NotNull Path root, boolean directories) throws IOException {
    return listing(root, directories, false).files();
  }

  /**
   * Everything Git does not ignore, plus, on request, the outermost ignored entries ({@code build/}, {@code .env.local}).
   * The tree reads ignored directories one level at a time; {@code ignored} is empty outside a Git work tree.
   */
  record Listing(List<String> files, List<String> ignored) {}

  static @NotNull Listing listing(@NotNull Path root, boolean directories, boolean withIgnored) throws IOException {
    List<String> fromGit = gitList(root, "--cached");
    List<String> files;
    List<String> ignoredEntries = new ArrayList<>();
    if (fromGit == null) {
      files = walk(root, directories, null);
    } else {
      files = new ArrayList<>();
      for (String path : fromGit) if (Files.isRegularFile(root.resolve(path))) files.add(path);
      if (directories) {
        List<String> ignored = gitList(root, "--ignored", "--directory");
        if (ignored != null) {
          files.addAll(walk(root, true, new java.util.HashSet<>(ignored)));
          if (withIgnored) for (String rel : ignored) {
            ProgressManager.checkCanceled();
            Path path = root.resolve(rel);
            if (rel.endsWith("/") ? Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) : Files.isRegularFile(path)) ignoredEntries.add(rel);
          }
        }
      }
    }
    files.sort(String.CASE_INSENSITIVE_ORDER);
    return new Listing(files, ignoredEntries);
  }

  private static @Nullable List<String> gitList(@NotNull Path root, String... options) {
    var args = new ArrayList<>(List.of("ls-files", "--others", "--exclude-standard", "-z"));
    args.addAll(List.of(options));
    return gitPaths(root, args, null);
  }

  private static @Nullable List<String> gitPaths(Path root, List<String> args, @Nullable List<String> input) {
    Process process;
    try {
      List<String> command = new ArrayList<>(List.of("git", "-C", root.toString()));
      command.addAll(args);
      process = new ProcessBuilder(command)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start();
    }
    catch (IOException e) {
      return null; // git is not installed
    }
    CompletableFuture<byte[]> output = CompletableFuture.supplyAsync(() -> {
      try (var stream = process.getInputStream()) {
        return stream.readAllBytes();
      }
      catch (IOException e) {
        return null;
      }
    });
    try {
      if (input != null) {
        // Bound the pipe write as well as waitFor. The caller writes while a separate worker drains stdout.
        process.onExit().orTimeout(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS).exceptionally(error -> process.destroyForcibly());
        try (var writer = process.outputWriter(StandardCharsets.UTF_8)) {
          for (String path : input) {
            writer.write(path);
            writer.write(0);
          }
        }
      }
      if (!process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        return null;
      }
      // check-ignore returns 1 for a successful batch with no matches.
      if (process.exitValue() != 0 && !(input != null && process.exitValue() == 1)) return null;
      byte[] bytes = output.get(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      if (bytes == null) return null;
      List<String> files = new ArrayList<>();
      for (String rel : new String(bytes, StandardCharsets.UTF_8).split("\0")) {
        if (!rel.isEmpty()) files.add(rel);
      }
      return files;
    }
    catch (InterruptedException e) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
      return null;
    }
    catch (Exception e) {
      process.destroyForcibly();
      return null;
    }
  }

  private static @NotNull List<String> walk(@NotNull Path root, boolean directories, @Nullable Set<String> ignored) throws IOException {
    List<String> files = new ArrayList<>();
    Files.walkFileTree(root, new SimpleFileVisitor<>() {
      @Override
      public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
        ProgressManager.checkCanceled();
        if (!dir.equals(root)) {
          String rel = root.relativize(dir).toString().replace('\\', '/') + "/";
          String name = dir.getFileName().toString();
          if (name.equals(".git") || (ignored == null ? SKIPPED_DIRS.contains(name) : ignored.contains(rel))) return FileVisitResult.SKIP_SUBTREE;
          if (directories) files.add(rel);
          if (files.size() >= MAX_FILES) return FileVisitResult.TERMINATE;
          if (ignored != null && Files.exists(dir.resolve(".git"))) return FileVisitResult.SKIP_SUBTREE;
        }
        return FileVisitResult.CONTINUE;
      }

      @Override
      public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
        if (ignored == null && attrs.isRegularFile()) files.add(root.relativize(file).toString().replace('\\', '/'));
        return files.size() >= MAX_FILES ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
      }

      @Override
      public FileVisitResult visitFileFailed(Path file, IOException exc) {
        return FileVisitResult.CONTINUE; // unreadable entries are simply left out
      }
    });
    return files;
  }
}
