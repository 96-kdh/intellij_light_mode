package org.lighteditfolder;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.SimpleTextAttributes;
import org.jetbrains.annotations.NotNull;

import javax.swing.JList;
import java.nio.file.Path;
import java.util.List;

/** Ctrl+Shift+N inside LightEdit: type part of a path to open a file from the current folder. */
public final class GotoFileAction extends LightFolderAction {
  public GotoFileAction() {
    super(true);
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    var mode = FolderFeatures.options().files();
    if (mode == FolderFeatures.Files.OFF) return;
    Project project = e.getProject();
    FolderWindow window = FolderWindows.context(e);
    Path root = window == null ? LightFolder.requireRoot(project) : window.root;
    if (root == null) return;
    List<String> files = LightFolder.listFiles(project, root);
    if (files == null) return;
    var popup = JBPopupFactory.getInstance().createPopupChooserBuilder(files)
      .setTitle("파일로 이동 — " + root)
      .setRenderer(new ColoredListCellRenderer<String>() {
        @Override
        protected void customizeCellRenderer(@NotNull JList<? extends String> list, String rel, int index, boolean selected, boolean focus) {
          int slash = rel.lastIndexOf('/');
          String name = rel.substring(slash + 1);
          setIcon(FileTypeManager.getInstance().getFileTypeByFileName(name).getIcon());
          append(name);
          if (slash >= 0) append("  " + rel.substring(0, slash), SimpleTextAttributes.GRAYED_ATTRIBUTES);
        }
      })
      .setNamerForFiltering(rel -> mode == FolderFeatures.Files.NAME ? rel.substring(rel.lastIndexOf('/') + 1) : rel)
      .setVisibleRowCount(20)
      .setItemChosenCallback(rel -> {
        if (window == null) LightFolder.open(root.resolve(rel), -1, 0);
        else window.open(root.resolve(rel), -1, 0);
      }).createPopup();
    if (window == null) popup.showCenteredInCurrentWindow(project);
    else popup.showInCenterOf(window.panel);
  }
}
