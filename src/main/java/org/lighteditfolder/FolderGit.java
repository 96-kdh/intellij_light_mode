package org.lighteditfolder;

import com.intellij.diff.*;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.WindowWrapper;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vfs.LocalFileSystem;
import org.jetbrains.annotations.Nullable;

import javax.swing.Timer;
import java.awt.Color;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/** Git data belongs to the folder/window, even though all editors have the same platform Project. */
final class FolderGit {
  interface Backend {
    @Nullable Snapshot read(Path folder, Set<Path> unsaved) throws VcsException;
    byte[] head(Path repository, Path path) throws VcsException;
    byte[] blob(Path repository, String id) throws VcsException;
    String submoduleHead(Path directory) throws VcsException;
  }
  record Blob(String mode, String id) {
    static final Blob EMPTY = new Blob("000000", "");
    static Blob of(String mode, String id) {
      return mode.equals("000000") || id.chars().allMatch(c -> c == '0') ? EMPTY : new Blob(mode, id);
    }
    boolean exists() { return !id.isEmpty(); }
  }
  record Change(String xy, boolean untracked, @Nullable Path original, Blob head, Blob index, String workMode,
                String submodule, @Nullable String conflictBase) {
    static final Change UNTRACKED = new Change("..", true, null, Blob.EMPTY, Blob.EMPTY, "", "", null);
    Change withUntracked() { return new Change(xy, true, original, head, index, workMode, submodule, conflictBase); }
    boolean newInHead() { return !head.exists() || "Theirs".equals(conflictBase) || "Merge Base".equals(conflictBase); }
    FileStatus status() {
      if (conflictBase != null) return FileStatus.MERGED_WITH_CONFLICTS;
      if (untracked) return FileStatus.UNKNOWN;
      if (xy.contains("A")) return FileStatus.ADDED;
      if (xy.contains("D")) return FileStatus.DELETED;
      return FileStatus.MODIFIED;
    }
  }
  record Snapshot(Path repository, String branch, Map<Path, Change> changes, Set<Path> unsaved) {}

  private final FolderWindow window;
  private final @Nullable Backend backend;
  private final Timer delay;
  private boolean running;
  private boolean dirty;
  private @Nullable Snapshot state;
  private Set<Path> requestedUnsaved = Set.of();
  private String message;

  FolderGit(FolderWindow window) {
    this.window = window;
    backend = ApplicationManager.getApplication().getService(Backend.class);
    message = backend == null ? "Git 플러그인이 꺼져 있습니다" : "Git 저장소 확인 중";
    delay = new Timer(220, e -> start());
    delay.setRepeats(false);
  }

  void refresh() {
    if (backend == null || window.isClosed() || !enabled()) return;
    dirty = true;
    if (!running) delay.restart();
  }

  void unsavedChanged() {
    if (window.changesVisible() && !window.unsavedPaths().equals(requestedUnsaved)) refresh();
  }

  @Nullable Snapshot snapshot() { return state; }
  Backend backend() { return backend; }

  private static boolean enabled() {
    var options = FolderFeatures.options();
    return options.changes() || options.gitStatus();
  }

  void featuresChanged() {
    if (enabled()) refresh();
    else {
      delay.stop();
      dirty = false;
      state = null;
    }
  }

  private void start() {
    if (running || window.isClosed() || !enabled()) return;
    running = true;
    dirty = false;
    Path folder = window.root;
    Set<Path> unsaved = window.changesVisible() ? window.unsavedPaths() : Set.of();
    requestedUnsaved = unsaved;
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      Snapshot result = null;
      String detail = "Git 저장소가 없는 폴더입니다";
      try { result = backend.read(folder, unsaved); }
      catch (VcsException | RuntimeException e) {
        detail = "Git 상태를 읽을 수 없습니다. " + e.getMessage();
        Logger.getInstance(FolderGit.class).debug(detail, e);
      }
      Snapshot completed = result;
      String reason = detail;
      ApplicationManager.getApplication().invokeLater(() -> {
        running = false;
        if (window.isClosed() || !enabled()) return;
        if (window.root.equals(folder)) {
          state = completed;
          message = completed == null ? reason : completed.repository().toString();
          window.updateGit();
        }
        if (dirty) delay.restart();
      });
    });
  }

  String label() { return state == null ? "Git" : "Git: " + state.branch(); }
  String detail() { return message; }
  boolean observes(Path changed) {
    return changed.startsWith(window.root) || (state != null && changed.startsWith(state.repository().resolve(".git")));
  }
  boolean availableFor(@Nullable Path file) {
    return file != null && state != null && file.startsWith(window.root) && file.startsWith(state.repository());
  }
  @Nullable Color color(Path file) {
    if (!FolderFeatures.options().gitStatus()) return null;
    var change = state == null ? null : state.changes().get(file);
    return change == null ? null : change.status().getColor();
  }
  @Nullable String status(Path file) {
    if (!FolderFeatures.options().gitStatus()) return null;
    var change = state == null ? null : state.changes().get(file);
    return change == null ? null : change.status().getText();
  }

  void compare(Path path) {
    if (!availableFor(path)) return;
    Path root = window.root;
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      try {
        Snapshot current = backend.read(root, Set.of());
        if (current == null || !path.startsWith(current.repository())) throw new VcsException("Git 저장소를 찾을 수 없습니다.");
        Change change = current.changes().get(path);
        Path base = change != null && change.original() != null ? change.original() : path;
        byte[] head = change != null && change.newInHead() ? null : backend.head(current.repository(), base);
        ApplicationManager.getApplication().invokeLater(() -> {
          if (window.isClosed()) return;
          var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
          if (file == null || file.isDirectory()) { error("파일을 찾을 수 없습니다. " + path); return; }
          var factory = DiffContentFactory.getInstance();
          try {
            var previous = head == null ? factory.createEmpty() : factory.createFromBytes(window.project, head, file);
            var doc = FileDocumentManager.getInstance().getCachedDocument(file);
            var working = doc == null ? factory.create(window.project, file) : factory.create(window.project, doc, file);
            var diff = new SimpleDiffRequest(path.getFileName() + " — " + current.branch(), previous, working,
              head == null ? "HEAD (새 파일)" : "HEAD · " + current.repository().relativize(base), "Working Tree · " + path.getFileName());
            DiffManager.getInstance().showDiff(window.project, diff, new DiffDialogHints(WindowWrapper.Mode.NON_MODAL, window.panel));
          } catch (IOException e) { error(e.getMessage()); }
        });
      } catch (VcsException | RuntimeException e) {
        ApplicationManager.getApplication().invokeLater(() -> { if (!window.isClosed()) error(e.getLocalizedMessage()); });
      }
    });
  }
  private void error(String message) { Messages.showErrorDialog(window.panel, message, "Compare with HEAD"); }
  void dispose() { delay.stop(); }
}
