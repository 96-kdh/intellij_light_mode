package org.lighteditfolder;

import com.intellij.icons.AllIcons;
import com.intellij.diff.DiffDialogHints;
import com.intellij.diff.DiffManager;
import com.intellij.diff.DiffRequestFactory;
import com.intellij.ide.lightEdit.LightEditService;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.FileTypeRegistry;
import com.intellij.openapi.fileTypes.UnknownFileType;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.WindowWrapper;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import javax.swing.JComponent;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Arrays;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** A popup owns a snapshot of the selection, including when focus moves to a dialog. */
final class TreeFileActions {
  static final Set<String> TREE_COMMANDS = Set.of("SynchronizeCurrentFile", "CompareTwoFiles", "CompareFileWithEditor", "ToggleReadOnlyAttribute");
  private final Project project;
  private final FolderSidePanel side;
  private final @Nullable FolderWindow window;
  private final Path root;
  private final List<Path> paths;
  private final VirtualFile[] files;

  TreeFileActions(Project project, FolderSidePanel side, @Nullable FolderWindow window, Path root, List<Path> paths) {
    this.project = project;
    this.side = side;
    this.window = window;
    this.root = root;
    this.paths = List.copyOf(paths);
    files = paths.stream().map(TreeFileActions::find)
      .filter(Objects::nonNull).toArray(VirtualFile[]::new);
  }

  DataContext context(JComponent origin) {
    var clipboard = new TreeClipboard(project, side, paths);
    return SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project)
      .add(PlatformDataKeys.COPY_PROVIDER, clipboard).add(PlatformDataKeys.PASTE_PROVIDER, clipboard)
      .add(PlatformDataKeys.CUT_PROVIDER, clipboard)
      .add(PlatformDataKeys.DELETE_ELEMENT_PROVIDER, new TreeDelete(project, side, window, root, paths))
      .add(PlatformCoreDataKeys.CONTEXT_COMPONENT, origin)
      .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, files)
      .add(CommonDataKeys.VIRTUAL_FILE, files.length == 1 ? files[0] : null).build();
  }

  DefaultActionGroup group() {
    var group = new DefaultActionGroup();
    Path path = paths.getFirst();
    boolean complete = files.length == paths.size();
    boolean single = complete && files.length == 1;
    boolean allFiles = complete && Arrays.stream(files).noneMatch(VirtualFile::isDirectory);
    if (single) {
      var create = DefaultActionGroup.createPopupGroup(() -> "New");
      create.add(action("File…", AllIcons.FileTypes.Any_type, () -> prompt(false, false)));
      create.add(action("Directory…", AllIcons.Nodes.Folder, () -> prompt(false, true)));
      group.add(create);
      if (!path.equals(root)) group.add(action("Rename…", null, () -> prompt(true, false)));
    }
    if (allFiles) group.add(action("Open in Editor", AllIcons.Actions.Edit, () -> {
      for (var file : files) if (file.isValid()) {
        if (window == null) LightFolder.open(file.toNioPath(), -1, 0);
        else window.open(file, true);
      }
    }));
    if (single) {
      addNative(group, "RevealIn");
      if (allFiles) addNative(group, "OpenInAssociatedApplication");
    }
    group.addSeparator();
    boolean withoutRoot = !paths.contains(root);
    if (complete && withoutRoot) addNative(group, "$Cut");
    if (complete) addNative(group, "$Copy");
    if (single) addNative(group, "$Paste");
    if (complete && withoutRoot) addNative(group, "$Delete");
    if (FolderFeatures.options().allows("SynchronizeCurrentFile"))
      group.add(action("Reload from Disk", AllIcons.Actions.Refresh, this::reload));
    if (single && files[0].isDirectory() && FolderFeatures.options().search() != FolderFeatures.Search.OFF) {
      group.add(action("Find in Files…", AllIcons.Actions.Find,
        () -> FindInFolderAction.open(project, window, side, path, null, false)));
      group.add(action("Replace in Files…", null,
        () -> FindInFolderAction.open(project, window, side, path, null, true)));
    }
    var copy = DefaultActionGroup.createPopupGroup(() -> "Copy Path/Reference");
    copy.add(action("Copy Absolute Path", AllIcons.Actions.Copy, () -> copy(Path::toString)));
    copy.add(action("Copy Path from Folder Root", null, () -> copy(p -> p.equals(root) ? "." : root.relativize(p).toString())));
    copy.add(action("Copy File Name", null, () -> copy(p -> p.getFileName() == null ? p.toString() : p.getFileName().toString())));
    copy.add(action("Copy File URI", null, () -> copy(p -> p.toUri().toASCIIString())));
    group.add(copy);
    if (complete && FolderFeatures.options().allows("CompareTwoFiles")) {
      if (single) group.add(action(files[0].isDirectory() ? "Compare Directory With…" : "Compare File With…",
        AllIcons.Actions.Diff, this::chooseComparison));
      else if (files.length == 2 && files[0].isDirectory() == files[1].isDirectory())
        group.add(action(files[0].isDirectory() ? "Compare Directories" : "Compare Files", AllIcons.Actions.Diff, () -> compare(files)));
      else if (allFiles && files.length == 3)
        group.add(action("Compare Three Files", AllIcons.Actions.Diff, () -> compare(files)));
    }
    if (single && allFiles) {
      var editing = window == null ? LightEditService.getInstance().getSelectedFile() : window.selectedFile();
      if (editing != null && !files[0].equals(editing) && FolderFeatures.options().allows("CompareFileWithEditor"))
        group.add(action("Compare with Current Editor", AllIcons.Actions.Diff, () -> compare(files[0], editing)));
      if (window != null && window.git.availableFor(path))
        group.add(action("Compare with HEAD…", AllIcons.Actions.Diff, () -> window.git.compare(path)));
    }
    if (allFiles && ((single && FolderFeatures.options().allows("ToggleReadOnlyAttribute")) || canShowTextProperties()))
      group.add(properties());
    return group;
  }

  private static void addNative(DefaultActionGroup group, String id) {
    if (!FolderFeatures.options().allows(id)) return;
    var action = ActionManager.getInstance().getActionOrStub(id);
    if (action != null) group.add(action);
  }

  void reload() {
    if (!FolderFeatures.options().allows("SynchronizeCurrentFile")) return;
    // Let the VFS and FileDocumentManager reconcile disk writes and unsaved editor buffers.
    VfsUtil.markDirtyAndRefresh(true, true, true, files);
    if (files.length != paths.size() || Arrays.stream(files).anyMatch(f -> !f.isValid() || f.isDirectory())) {
      if (!root.equals(side.getRoot())) return;
      if (window == null) side.load(root);
      else window.refreshTreeSoon();
    }
    if (window != null) window.git.refresh();
  }

  private void chooseComparison() {
    var first = files[0];
    boolean directory = first.isDirectory();
    var chooser = new FileChooserDescriptor(!directory, directory, false, false, false, false);
    chooser.setTitle(directory ? "Compare Directory With" : "Compare File With");
    FileChooser.chooseFiles(chooser, project, side, first, chosen -> {
      if (!chosen.isEmpty()) compare(first, chosen.getFirst());
    });
  }

  private void compare(VirtualFile... selection) {
    for (var file : selection) if (!file.isValid()) return;
    var factory = DiffRequestFactory.getInstance();
    var request = selection.length == 2 ? factory.createFromFiles(project, selection[0], selection[1])
      : factory.createFromFiles(project, selection[0], selection[1], selection[2]);
    DiffManager.getInstance().showDiff(project, request, new DiffDialogHints(WindowWrapper.Mode.NON_MODAL, side));
  }

  private boolean canShowTextProperties() {
    var types = FileTypeRegistry.getInstance();
    for (var file : files) {
      var type = types.getFileTypeByFileName(file.getName());
      if (file.isDirectory() || FileUtilRt.isTooLarge(file.getLength()) || (type != UnknownFileType.INSTANCE && type.isBinary())) return false;
    }
    var options = FolderFeatures.options();
    return (files.length == 1 && options.allows("ChangeFileEncodingAction")) || options.allows("ConvertToWindowsLineSeparators")
      || options.allows("ConvertToUnixLineSeparators") || options.allows("ConvertToMacLineSeparators");
  }

  private DefaultActionGroup properties() {
    var group = DefaultActionGroup.createPopupGroup(() -> "File Properties");
    // Keep the parent menu from updating each child to determine whether this submenu is empty.
    group.getTemplatePresentation().setHideGroupIfEmpty(false);
    group.getTemplatePresentation().setDisableGroupIfEmpty(false);
    if (files.length == 1 && FolderFeatures.options().allows("ToggleReadOnlyAttribute")) {
      boolean writable = files[0].isWritable();
      group.add(action(writable ? "Make Read-only" : "Make Writable", null, () -> setWritable(files[0], !writable)));
    }
    if (canShowTextProperties()) {
      if (files.length == 1) addNative(group, "ChangeFileEncodingAction");
      addNative(group, "ConvertToWindowsLineSeparators");
      addNative(group, "ConvertToUnixLineSeparators");
      addNative(group, "ConvertToMacLineSeparators");
    }
    return group;
  }

  private void setWritable(VirtualFile file, boolean writable) {
    if (!file.isValid() || file.isWritable() == writable) return;
    var docs = FileDocumentManager.getInstance();
    var doc = docs.getCachedDocument(file);
    if (!writable && doc != null && docs.isDocumentUnsaved(doc)) {
      if (Messages.showYesNoDialog(side, file.getPresentableUrl(), "Save Before Making Read-only?", null) != Messages.YES) return;
      docs.saveDocument(doc);
      if (docs.isDocumentUnsaved(doc)) {
        Messages.showErrorDialog(side, "변경 내용을 저장할 수 없습니다. " + file.getPresentableUrl(), "File Properties");
        return;
      }
    }
    try { WriteAction.run(() -> file.setWritable(writable)); }
    catch (IOException ex) { Messages.showErrorDialog(side, ex.getLocalizedMessage(), "File Properties"); }
  }

  static AnAction action(String title, @Nullable Icon icon, Runnable run) {
    var action = new LightFolderAction(true) {
      @Override public void actionPerformed(@NotNull AnActionEvent event) { run.run(); }
    };
    action.getTemplatePresentation().setText(title, false);
    action.getTemplatePresentation().setIcon(icon);
    return action;
  }

  private void copy(Function<Path, String> format) {
    CopyPasteManager.getInstance().setContents(new StringSelection(paths.stream().map(format).collect(Collectors.joining(System.lineSeparator()))));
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
