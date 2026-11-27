package org.lighteditfolder;

import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.vcs.VcsException;
import git4idea.commands.GitBinaryHandler;
import git4idea.commands.GitCommand;
import git4idea.config.GitExecutableManager;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;

/** Optional Git4Idea service. Porcelain v2 supplies the branch and all file statuses in one batch. */
public final class BundledGit implements FolderGit.Backend {
  private static byte[] run(Path folder, GitCommand command, String... args) throws VcsException {
    var executable = GitExecutableManager.getInstance().getExecutable(null, folder);
    var handler = new GitBinaryHandler(folder.toFile(), executable, command);
    handler.setSilent(true);
    handler.addCustomEnvironmentVariable("GIT_OPTIONAL_LOCKS", "0");
    handler.addParameters(args);
    return handler.run();
  }

  @Override public @Nullable FolderGit.Snapshot read(Path folder, Set<Path> unsaved) throws VcsException {
    Path marker = folder;
    while (marker != null && !Files.exists(marker.resolve(".git"))) marker = marker.getParent();
    if (marker == null) return null;
    // Resolve the actual worktree root. Open folders can be subdirectories or linked worktrees.
    String top = new String(run(folder, GitCommand.REV_PARSE, "--show-toplevel"), StandardCharsets.UTF_8).stripTrailing();
    Path repository = Path.of(top).toAbsolutePath().normalize();
    byte[] status = run(folder, GitCommand.STATUS, "--porcelain=v2", "--branch", "-z", "--untracked-files=all", "--", ".");
    var snapshot = parse(repository, status, unsaved);
    // Git only sees saved files. Query the index for dirty editor buffers absent from status, excluding ignored files.
    var missing = unsaved.stream().filter(path -> path.startsWith(folder) && !snapshot.changes().containsKey(path)).toList();
    if (missing.isEmpty()) return snapshot;
    var changes = new HashMap<>(snapshot.changes());
    for (int start = 0; start < missing.size(); ) {
      var args = new ArrayList<>(java.util.List.of("--stage", "-z", "--"));
      int length = 0;
      do {
        String path = ":(top,literal)" + repository.relativize(missing.get(start++)).toString().replace('\\', '/');
        args.add(path);
        length += path.length() + 4;
      } while (start < missing.size() && length < 12000);
      byte[] listed = run(repository, GitCommand.LS_FILES, args.toArray(String[]::new));
      for (String row : new String(listed, StandardCharsets.UTF_8).split("\0")) {
        int tab = row.indexOf('\t');
        if (tab < 0) continue;
        String[] info = row.substring(0, tab).split(" ");
        if (info.length != 3 || !info[2].equals("0")) continue;
        var blob = FolderGit.Blob.of(info[0], info[1]);
        changes.put(repository.resolve(row.substring(tab + 1)), new FolderGit.Change("..", false, null, blob, blob, info[0], "", null));
      }
    }
    return new FolderGit.Snapshot(repository, snapshot.branch(), Map.copyOf(changes), unsaved);
  }

  static FolderGit.Snapshot parse(Path repository, byte[] status, Set<Path> unsaved) {
    String branch = "", oid = "";
    var changes = new HashMap<Path, FolderGit.Change>();
    String[] records = new String(status, StandardCharsets.UTF_8).split("\0");
    for (int i = 0; i < records.length; i++) {
      String row = records[i];
      if (row.startsWith("# branch.head ")) branch = row.substring(14);
      else if (row.startsWith("# branch.oid ")) oid = row.substring(13);
      else if (row.startsWith("? ")) {
        changes.merge(repository.resolve(row.substring(2)), FolderGit.Change.UNTRACKED, (tracked, ignored) -> tracked.withUntracked());
      } else if (row.startsWith("1 ") || row.startsWith("2 ") || row.startsWith("u ")) {
        char type = row.charAt(0);
        int count = type == '1' ? 9 : type == '2' ? 10 : 11;
        String[] fields = row.split(" ", count);
        if (fields.length != count) continue;
        String xy = fields[1];
        Path original = type == '2' && i + 1 < records.length ? repository.resolve(records[++i]) : null;
        FolderGit.Blob head, index;
        String workMode, conflict = null;
        if (type == 'u') {
          var ours = FolderGit.Blob.of(fields[4], fields[8]);
          var theirs = FolderGit.Blob.of(fields[5], fields[9]);
          head = ours.exists() ? ours : theirs.exists() ? theirs : FolderGit.Blob.of(fields[3], fields[7]);
          conflict = ours.exists() ? "Ours" : theirs.exists() ? "Theirs" : "Merge Base";
          index = FolderGit.Blob.EMPTY;
          workMode = fields[6];
        } else {
          head = FolderGit.Blob.of(fields[3], fields[6]);
          index = FolderGit.Blob.of(fields[4], fields[7]);
          workMode = fields[5];
        }
        Path path = repository.resolve(fields[count - 1]);
        var change = new FolderGit.Change(xy, false, original, head, index, workMode, fields[2], conflict);
        changes.merge(path, change, (first, tracked) -> first.untracked() ? tracked.withUntracked() : tracked);
      }
    }
    if (branch.equals("(detached)")) branch = "DETACHED " + oid.substring(0, Math.min(8, oid.length()));
    return new FolderGit.Snapshot(repository, branch, Map.copyOf(changes), unsaved);
  }

  @Override public byte[] head(Path repository, Path path) throws VcsException {
    return run(repository, GitCommand.SHOW, "HEAD:" + repository.relativize(path).toString().replace('\\', '/'));
  }

  @Override public byte[] blob(Path repository, String id) throws VcsException {
    String size = new String(run(repository, GitCommand.CAT_FILE, "-s", id), StandardCharsets.US_ASCII).trim();
    if (FileUtilRt.isTooLarge(Long.parseLong(size))) throw new VcsException("IDEA의 파일 크기 제한을 초과해 미리볼 수 없습니다.");
    return run(repository, GitCommand.CAT_FILE, "blob", id);
  }

  @Override public String submoduleHead(Path directory) throws VcsException {
    return new String(run(directory, GitCommand.REV_PARSE, "--verify", "HEAD"), StandardCharsets.US_ASCII).trim();
  }
}
