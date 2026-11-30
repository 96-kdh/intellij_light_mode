package org.lighteditfolder;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

public final class FolderSettingsAction extends LightFolderAction {
  public FolderSettingsAction() { super(true); }

  static void open(Project project) {
    ShowSettingsUtil.getInstance().showSettingsDialog(project, FolderConfigurable.class);
  }

  @Override public void actionPerformed(@NotNull AnActionEvent e) { open(e.getProject()); }
}
