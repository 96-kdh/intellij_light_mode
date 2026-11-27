package org.lighteditfolder;

import com.intellij.diff.DiffContentFactory;
import com.intellij.diff.contents.DiffContent;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.diff.util.DiffUserDataKeys;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.vcsUtil.VcsUtil;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class GitReview {
  enum Group {
    CONFLICT("Conflicts"), STAGED("Staged"), UNSTAGED("Unstaged"), UNTRACKED("Unversioned Files");
    final String title;
    Group(String title) { this.title = title; }
  }

  record Key(Group group, Path path) {}
  record Item(Key key, Path before, char code, FolderGit.Change change, boolean unsaved) {
    Path path() { return key.path(); }
    boolean staged() { return key.group() == Group.STAGED; }
    FolderGit.Blob left() {
      return switch (key.group()) {
        case STAGED, CONFLICT -> change.head();
        case UNSTAGED -> change.index();
        case UNTRACKED -> FolderGit.Blob.EMPTY;
      };
    }
    String leftName() {
      return switch (key.group()) {
        case STAGED -> "HEAD";
        case UNSTAGED -> "Index";
        case UNTRACKED -> "Empty";
        case CONFLICT -> change.conflictBase();
      };
    }
    String kind() {
      return switch (code) {
        case '?' -> "Unversioned"; case 'A' -> "Added"; case 'D' -> "Deleted";
        case 'R' -> "Renamed"; case 'C' -> "Copied"; case 'U' -> "Conflict";
        case 'T' -> "Type changed"; default -> "Modified";
      };
    }
    FileStatus color() {
      return switch (code) {
        case '?' -> FileStatus.UNKNOWN; case 'A','C' -> FileStatus.ADDED;
        case 'D' -> FileStatus.DELETED; case 'U' -> FileStatus.MERGED_WITH_CONFLICTS; default -> FileStatus.MODIFIED;
      };
    }
    boolean workTreeMissing() { return key.group() != Group.UNTRACKED && change.workMode().equals("000000"); }
  }

  static List<Item> items(FolderGit.Snapshot snapshot) {
    var items = new ArrayList<Item>();
    snapshot.changes().forEach((path, c) -> {
      boolean unsaved = snapshot.unsaved().contains(path);
      char x = c.xy().charAt(0), y = c.xy().charAt(1);
      if (c.conflictBase() != null) {
        items.add(new Item(new Key(Group.CONFLICT, path), path, 'U', c, unsaved));
        return;
      }
      if (x != '.') items.add(new Item(new Key(Group.STAGED, path), original(c, x, path), x, c, false));
      if (y != '.' || (unsaved && c.index().exists() && !c.untracked())) {
        items.add(new Item(new Key(Group.UNSTAGED, path), original(c, y, path), y == '.' ? 'M' : y, c, unsaved));
      }
      if (c.untracked()) items.add(new Item(new Key(Group.UNTRACKED, path), path, '?', c, unsaved));
    });
    items.sort(Comparator.comparing((Item row) -> row.key().group()).thenComparing(Item::path));
    return items;
  }

  private static Path original(FolderGit.Change c, char kind, Path path) {
    return (kind == 'R' || kind == 'C') && c.original() != null ? c.original() : path;
  }

  /** Only the selected row reads blobs. Object IDs pin both sides of a staged change to the same status snapshot. */
  record Contents(byte @Nullable [] left, byte @Nullable [] right, boolean liveFile) {}
  static Contents read(FolderGit.Backend git, Path repo, Item item) throws IOException, VcsException {
    byte[] left = bytes(git, repo, item.left());
    ProgressManager.checkCanceled();
    if (item.staged()) return new Contents(left, bytes(git, repo, item.change().index()), false);
    Path file = item.path();
    if (item.workTreeMissing()) return new Contents(left, null, false);
    if (Files.isSymbolicLink(file)) return new Contents(left, Files.readSymbolicLink(file).toString().getBytes(StandardCharsets.UTF_8), false);
    if (item.change().workMode().equals("160000") && Files.isDirectory(file)) {
      String revision = Files.exists(file.resolve(".git")) ? "Subproject commit " + git.submoduleHead(file) : "Submodule not initialized";
      String sub = item.change().submodule();
      if (sub.length() == 4 && (sub.charAt(2) != '.' || sub.charAt(3) != '.')) revision += "-dirty";
      return new Contents(left, (revision + "\n").getBytes(StandardCharsets.UTF_8), false);
    }
    if (!Files.isRegularFile(file)) return new Contents(left, null, false);
    if (FileUtilRt.isTooLarge(Files.size(file))) throw new IOException("IDEA의 파일 크기 제한을 초과해 미리볼 수 없습니다.");
    return new Contents(left, null, true);
  }

  private static byte @Nullable [] bytes(FolderGit.Backend git, Path repo, FolderGit.Blob ref) throws VcsException {
    if (!ref.exists()) return null;
    if (ref.mode().equals("160000")) return ("Subproject commit " + ref.id() + "\n").getBytes(StandardCharsets.UTF_8);
    return git.blob(repo, ref.id());
  }

  static SimpleDiffRequest request(Project project, Path repo, Item item, Contents data) throws IOException {
    var factory = DiffContentFactory.getInstance();
    var left = content(factory, project, item.before(), data.left());
    DiffContent right;
    if (data.liveFile()) {
      var fs = LocalFileSystem.getInstance();
      var docs = FileDocumentManager.getInstance();
      var file = fs.findFileByNioFile(item.path());
      var doc = file == null ? null : docs.getCachedDocument(file);
      // A preview reads the live buffer. Refreshing a dirty file can open IDEA's disk-conflict dialog.
      if (doc == null || !docs.isDocumentUnsaved(doc)) {
        file = fs.refreshAndFindFileByNioFile(item.path());
        doc = file == null ? null : docs.getCachedDocument(file);
      }
      if (file == null || file.isDirectory()) right = factory.createEmpty();
      else {
        right = doc == null ? factory.create(project, file) : factory.create(project, doc, file);
      }
    } else right = content(factory, project, item.path(), data.right());
    String leftMode = item.left().mode();
    String rightMode = item.staged() ? item.change().index().mode() : item.change().workMode();
    boolean showModes = item.code() == 'T' || (!leftMode.equals("000000") && !rightMode.isBlank() &&
      !rightMode.equals("000000") && !rightMode.equals(leftMode));
    String leftTitle = item.leftName() + " · " + repo.relativize(item.before()) + (showModes ? " (" + leftMode + ")" : "");
    String rightTitle = (item.staged() ? "Index" : "Working Tree") + " · " + repo.relativize(item.path()) +
      (showModes ? " (" + rightMode + ")" : "") + (item.unsaved() ? " · 저장 전" : "");
    var diff = new SimpleDiffRequest(item.path().getFileName() + " — " + item.kind(), left, right, leftTitle, rightTitle);
    diff.putUserData(DiffUserDataKeys.FORCE_READ_ONLY, true);
    return diff;
  }

  private static DiffContent content(DiffContentFactory factory, Project project, Path path, byte @Nullable [] bytes) throws IOException {
    return bytes == null ? factory.createEmpty() : factory.createFromBytes(project, bytes, VcsUtil.getFilePath(path, false));
  }

  private GitReview() {}
}
