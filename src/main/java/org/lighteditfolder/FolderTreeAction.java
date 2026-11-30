package org.lighteditfolder;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;

/** Alt+1 inside LightEdit: shows or hides the folder tree on the left of the window. */
public final class FolderTreeAction extends LightFolderAction {
  public FolderTreeAction() {
    super(true);
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    if (!FolderFeatures.options().tree()) return;
    FolderWindow window = FolderWindows.context(e);
    if (window != null) { window.toggleTree(); return; }
    Project project = e.getProject();
    if (project == null) return;
    Path root = LightFolder.requireRoot(project);
    if (root != null) SidePanels.toggle(project, root);
  }
}
