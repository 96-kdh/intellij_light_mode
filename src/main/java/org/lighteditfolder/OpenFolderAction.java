package org.lighteditfolder;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;

/** Picks a folder and opens it in the LightEdit window with its file tree on the left. */
public final class OpenFolderAction extends LightFolderAction {
  public OpenFolderAction() {
    super(false);
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    FolderWindow window = FolderWindows.context(e);
    Path current = window == null ? LightFolderSettings.getInstance().getRoot() : window.root;
    VirtualFile toSelect = current == null ? null : LocalFileSystem.getInstance().findFileByNioFile(current);
    VirtualFile chosen = FileChooser.chooseFile(FileChooserDescriptorFactory.createSingleFolderDescriptor(),
      window == null ? null : window.panel, e.getProject(), toSelect);
    if (chosen == null) return;
    openAndShowTree(e.getProject(), chosen.toNioPath());
  }

  static void openAndShowTree(Project origin, @NotNull Path root) {
    if (FolderWindows.shared()) { FolderWindows.get().open(root); return; }
    if (FolderLauncher.openIfInstalled(origin, root)) return;
    Project lightProject = LightFolder.switchTo(root);
    if (lightProject == null) return;
    ApplicationManager.getApplication().invokeLater(() -> SidePanels.show(lightProject, root, true));
  }
}
