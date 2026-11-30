package org.lighteditfolder;

import com.intellij.ide.lightEdit.LightEdit;
import com.intellij.ide.lightEdit.LightEditCompatible;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAwareAction;
import org.jetbrains.annotations.NotNull;

/**
 * Base for this plugin's actions. LightEdit disables every action that is not {@link LightEditCompatible}.
 * Actions that only make sense inside the LightEdit window stay disabled elsewhere, so they can reuse the usual
 * shortcuts (Ctrl+Shift+N, Ctrl+Shift+F, Alt+1) without taking them away from normal project windows.
 */
abstract class LightFolderAction extends DumbAwareAction implements LightEditCompatible {
  private final boolean lightEditOnly;

  LightFolderAction(boolean lightEditOnly) {
    this.lightEditOnly = lightEditOnly;
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }

  @Override
  public void update(@NotNull AnActionEvent e) {
    boolean inLightEdit = LightEdit.owns(e.getProject());
    e.getPresentation().setEnabledAndVisible(inLightEdit
      ? FolderFeatures.options().allows(e.getActionManager().getId(this)) : !lightEditOnly);
  }
}
