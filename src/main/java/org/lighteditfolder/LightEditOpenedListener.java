package org.lighteditfolder;

import com.intellij.ide.lightEdit.LightEditServiceListener;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.wm.WindowManager;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;

/** Brings the folder side panel back whenever the LightEdit window is (re)opened, e.g. by `idea64.exe -e`. */
public final class LightEditOpenedListener implements LightEditServiceListener {
  @Override
  public void lightEditWindowOpened(@NotNull Project project) {
    Path root = LightFolderSettings.getInstance().getRoot();
    ApplicationManager.getApplication().invokeLater(() -> {
      if (project.isDisposed()) return;
      var frame = WindowManager.getInstance().getFrame(project);
      if (FolderWindows.shared() && (frame == null || !frame.isShowing())) return;
      if (SystemInfo.isWindows) WindowsIdentity.applyTo(frame);
      LightRecentMenus.install(frame);
      if (!FolderWindows.shared() && root != null) SidePanels.show(project, root, false);
      var open = ActionManager.getInstance().getAction("OpenFile");
      if (open instanceof LightWindowOpenAction) {
        Logger.getInstance(LightEditOpenedListener.class).info("LightEdit File menu action: " + open.getTemplatePresentation().getText());
      }
    });
  }

  @Override
  public void lightEditWindowClosed(@NotNull Project project) {
    // This event runs after the close is accepted and before the HWND is released.
    if (SystemInfo.isWindows) WindowsIdentity.clearFrom(WindowManager.getInstance().getFrame(project));
  }
}
