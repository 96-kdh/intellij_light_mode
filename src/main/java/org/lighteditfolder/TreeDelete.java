package org.lighteditfolder;

import com.intellij.ide.DeleteProvider;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Backs IDEA's Delete action ({@code $Delete}, the Delete key) in the folder tree. Moves to the Recycle Bin by default.
 * Open tabs of deleted files close through the VFS listener in {@link FolderWindows}.
 */
final class TreeDelete implements DeleteProvider, DumbAware {
  private static final int SHOWN_NAMES = 10;
  private final Project project;
  private final FolderSidePanel side;
  private final @Nullable FolderWindow window;
  private final Path root;
  private final List<Path> paths;

  TreeDelete(Project project, FolderSidePanel side, @Nullable FolderWindow window, Path root, List<Path> paths) {
    this.project = project;
    this.side = side;
    this.window = window;
    this.root = root;
    this.paths = topLevel(paths);
  }

  @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }

  @Override public boolean canDeleteElement(@NotNull DataContext dataContext) {
    if (paths.isEmpty() || !FolderFeatures.options().allows("$Delete")) return false;
    for (Path path : paths) if (!path.startsWith(root) || path.equals(root)) return false;
    return true;
  }

  @Override public void deleteElement(@NotNull DataContext dataContext) {
    if (!canDeleteElement(dataContext)) return;
    boolean trash = Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.MOVE_TO_TRASH);
    int answer = trash
      ? Messages.showYesNoCancelDialog(side, message(), "Delete", "휴지통으로 이동", "영구 삭제", "취소", Messages.getQuestionIcon())
      : Messages.showOkCancelDialog(side, message(), "Delete", "영구 삭제", "취소", Messages.getWarningIcon());
    if (trash ? answer == Messages.CANCEL || answer == -1 : answer != Messages.OK) return;
    boolean toTrash = trash && answer == Messages.YES;
    if (!toTrash && trash && Messages.showOkCancelDialog(side, "휴지통을 거치지 않으므로 되돌릴 수 없습니다.\n" + message(),
        "영구 삭제", "영구 삭제", "취소", Messages.getWarningIcon()) != Messages.OK) return;
    try {
      if (toTrash) moveToTrash();
      else deletePermanently();
    } catch (IOException | RuntimeException e) {
      Messages.showErrorDialog(side, e.getLocalizedMessage(), "Delete");
    } finally {
      var parents = paths.stream().map(Path::getParent).distinct().toList();
      // Trash deletes outside the VFS; a refresh turns them into VFS delete events for the windows' listener.
      LocalFileSystem.getInstance().refreshNioFiles(parents, true, false, () -> {
        if (window == null) { if (root.equals(side.getRoot())) side.load(root); }
        else window.refreshTreeSoon();
      });
    }
  }

  private String message() {
    var names = paths.stream().limit(SHOWN_NAMES).map(p -> root.relativize(p) +
      (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) ? "\\" : "")).collect(Collectors.joining("\n"));
    if (paths.size() > SHOWN_NAMES) names += "\n… 외 " + (paths.size() - SHOWN_NAMES) + "개";
    String header = paths.size() == 1 ? "다음 항목을 삭제할까요?" : paths.size() + "개 항목을 삭제할까요?";
    return header + "\n\n" + names + (hasUnsaved() ? "\n\n저장하지 않은 변경 내용도 함께 사라집니다." : "");
  }

  private boolean hasUnsaved() {
    var docs = FileDocumentManager.getInstance();
    for (var doc : docs.getUnsavedDocuments()) {
      var file = docs.getFile(doc);
      if (file != null && file.isInLocalFileSystem() && paths.stream().anyMatch(file.toNioPath()::startsWith)) return true;
    }
    return false;
  }

  private void moveToTrash() throws IOException {
    var failed = new ArrayList<Path>();
    ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
      for (Path path : paths) {
        ProgressManager.checkCanceled();
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) continue;
        if (!Desktop.getDesktop().moveToTrash(path.toFile())) failed.add(path);
      }
    }, "휴지통으로 이동", true, project);
    if (!failed.isEmpty()) throw new IOException("휴지통으로 옮기지 못했습니다.\n" +
      failed.stream().map(Path::toString).collect(Collectors.joining("\n")));
  }

  private void deletePermanently() throws IOException {
    var fs = LocalFileSystem.getInstance();
    var files = new ArrayList<VirtualFile>();
    for (Path path : paths) {
      var file = fs.refreshAndFindFileByNioFile(path);
      if (file != null) files.add(file);
    }
    WriteCommandAction.writeCommandAction(project).withName("Delete").run(() -> {
      for (var file : files) if (file.isValid()) file.delete(this);
    });
  }

  /** A selected folder already covers its selected descendants. */
  static List<Path> topLevel(List<Path> paths) {
    var selected = new LinkedHashSet<Path>();
    for (Path path : paths) selected.add(path.toAbsolutePath().normalize());
    return selected.stream().filter(path -> {
      for (Path parent = path.getParent(); parent != null; parent = parent.getParent()) if (selected.contains(parent)) return false;
      return true;
    }).toList();
  }
}
