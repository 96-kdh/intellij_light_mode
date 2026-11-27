package org.lighteditfolder;

import com.intellij.openapi.progress.ProgressManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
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

  /** Paths relative to {@code root}, '/'-separated and sorted. */
  static @NotNull List<String> list(@NotNull Path root) throws IOException {
    return list(root, false);
  }

  /** The tree also needs real directories, including directories Git cannot track. Directory paths end in '/'. */
  static @NotNull List<String> list(@NotNull Path root, boolean directories) throws IOException {
    List<String> fromGit = gitList(root, "--cached");
    List<String> files;
    if (fromGit == null) {
      files = walk(root, directories, null);
    } else {
      files = new ArrayList<>();
      for (String path : fromGit) if (Files.isRegularFile(root.resolve(path))) files.add(path);
      if (directories) {
        List<String> ignored = gitList(root, "--ignored", "--directory");
        if (ignored != null) files.addAll(walk(root, true, new java.util.HashSet<>(ignored)));
      }
    }
    files.sort(String.CASE_INSENSITIVE_ORDER);
    return files;
  }

  private static @Nullable List<String> gitList(@NotNull Path root, String... options) {
    Process process;
    try {
      List<String> command = new ArrayList<>(List.of("git", "-C", root.toString(), "ls-files", "--others", "--exclude-standard", "-z"));
      command.addAll(List.of(options));
      process = new ProcessBuilder(command)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start();
    }
    catch (IOException e) {
      return null; // git is not installed
    }
    CompletableFuture<byte[]> output = CompletableFuture.supplyAsync(() -> {
      try {
        return process.getInputStream().readAllBytes();
      }
      catch (IOException e) {
        return null;
      }
    });
    try {
      if (!process.waitFor(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        return null;
      }
      byte[] bytes = output.get(GIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
      if (process.exitValue() != 0 || bytes == null) return null; // not a git work tree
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
