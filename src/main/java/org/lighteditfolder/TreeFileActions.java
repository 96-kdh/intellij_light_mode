package org.lighteditfolder;

import com.intellij.icons.AllIcons;
import com.intellij.ide.actions.RevealFileAction;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

/** A popup owns a snapshot of the selection, including when focus moves to a dialog. */
final class TreeFileActions {
  private final Project project;
  private final FolderSidePanel side;
  private final @Nullable FolderWindow window;
  private final Path root;
  private final List<Path> paths;

  TreeFileActions(Project project, FolderSidePanel side, @Nullable FolderWindow window, Path root, List<Path> paths) {
    this.project = project;
    this.side = side;
    this.window = window;
    this.root = root;
    this.paths = List.copyOf(paths);
  }

  DefaultActionGroup group() {
    var group = new DefaultActionGroup();
    Path path = paths.getFirst();
    if (paths.size() == 1) {
      var create = DefaultActionGroup.createPopupGroup(() -> "New");
      create.add(action("File…", AllIcons.FileTypes.Any_type, () -> prompt(false, false)));
      create.add(action("Directory…", AllIcons.Nodes.Folder, () -> prompt(false, true)));
      group.add(create);
      if (!path.equals(root)) group.add(action("Rename…", null, () -> prompt(true, false)));
    }
    group.add(action("Copy Absolute Path", AllIcons.Actions.Copy, () -> copy(false)));
    group.add(action("Copy Path from Folder Root", AllIcons.Actions.Copy, () -> copy(true)));
    if (paths.size() == 1) {
      group.add(action(RevealFileAction.getActionName(), AllIcons.Actions.Show, () -> RevealFileAction.openFile(path)));
      if (window != null && !Files.isDirectory(path) && window.git.availableFor(path)) {
        group.addSeparator();
        group.add(action("Compare with HEAD…", AllIcons.Actions.Diff, () -> window.git.compare(path)));
      }
    }
    return group;
  }

  static AnAction action(String title, @Nullable Icon icon, Runnable run) {
    var action = new LightFolderAction(true) {
      @Override public void actionPerformed(@NotNull AnActionEvent event) { run.run(); }
    };
    action.getTemplatePresentation().setText(title, false);
    action.getTemplatePresentation().setIcon(icon);
    return action;
  }

  String pathText(boolean relative) {
    return paths.stream().map(path -> {
      if (!relative) return path.toString();
      return root.equals(path) ? "." : root.relativize(path).toString();
    }).collect(Collectors.joining(System.lineSeparator()));
  }

  private void copy(boolean relative) {
    CopyPasteManager.getInstance().setContents(new StringSelection(pathText(relative)));
  }

  private void prompt(boolean rename, boolean directory) {
    Path selected = paths.getFirst();
    String title = rename ? "Rename" : directory ? "New Directory" : "New File";
    String name = Messages.showInputDialog(side, rename ? selected.toString() : parentForCreate(selected).toString(),
      title, null, rename ? selected.getFileName().toString() : "", null);
    if (name == null) return;
    try { change(name, rename, directory); }
    catch (IOException | RuntimeException e) { Messages.showErrorDialog(side, e.getLocalizedMessage(), title); }
  }

  private Path parentForCreate(Path path) { return Files.isDirectory(path) ? path : path.getParent(); }

  VirtualFile change(String name, boolean rename, boolean directory) throws IOException {
    var fs = LocalFileSystem.getInstance();
    if (name.isBlank() || name.equals(".") || name.equals("..") || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || !fs.isValidName(name))
      throw new IOException("파일 이름을 확인해 주세요.");
    Path selected = paths.getFirst();
    if (rename && selected.equals(root)) throw new IOException("열린 폴더의 루트입니다.");
    Path parent = rename ? selected.getParent() : parentForCreate(selected);
    var parentFile = find(parent);
    if (parentFile == null || !parentFile.isDirectory()) throw new IOException("폴더를 찾을 수 없습니다. " + parent);
    VirtualFile original = rename ? find(selected) : null;
    if (rename && original == null) throw new IOException("파일을 찾을 수 없습니다. " + selected);
    VirtualFile changed = WriteCommandAction.writeCommandAction(project).withName(rename ? "Rename" : directory ? "New Directory" : "New File")
      .<VirtualFile, IOException>compute(() -> {
        if (rename) { original.rename(this, name); return original; }
        return directory ? parentFile.createChildDirectory(this, name) : parentFile.createChildData(this, name);
      });
    Path next = changed.toNioPath();
    if (window != null) FolderWindows.get().filesChanged(rename ? selected : null, next, window);
    else side.load(root, next);
    if (!rename && !directory) {
      if (window != null) window.open(changed, true);
      else LightFolder.open(next, -1, 0);
    }
    return changed;
  }

  private static VirtualFile find(Path path) {
    var fs = LocalFileSystem.getInstance();
    var file = fs.findFileByNioFile(path);
    return file != null ? file : fs.refreshAndFindFileByNioFile(path);
  }
}
