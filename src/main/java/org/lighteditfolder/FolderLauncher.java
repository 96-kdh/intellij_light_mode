package org.lighteditfolder;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.SystemInfo;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Hand the whole folder to the per-folder launcher. File paths are separate process arguments. */
final class FolderLauncher {
  private static final Logger LOG = Logger.getInstance(FolderLauncher.class);

  private FolderLauncher() {}

  static @Nullable Path executable() {
    if (!SystemInfo.isWindows) return null;
    String local = System.getenv("LOCALAPPDATA");
    if (local == null) return null;
    Path launcher = Path.of(local, "LightEditWindows", "App", "LightEdit.exe");
    return Files.isRegularFile(launcher) ? launcher : null;
  }

  static boolean openIfInstalled(@Nullable Project origin, @Nullable Path root) {
    Path launcher = executable();
    if (launcher == null) return false;
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      try {
        ProcessBuilder builder = new ProcessBuilder(launcher.toString());
        if (root != null) builder.command().add(root.toString());
        Process process = builder
          .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        process.getOutputStream().close();
        int exit = process.waitFor();
        if (exit != 0) return; // The GUI launcher reports dispatch failures to the user.
        RecentCatalog.invalidate();
        if (root != null) ApplicationManager.getApplication().invokeLater(() -> LightFolderSettings.getInstance().remember(root));
      }
      catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      catch (IOException e) {
        LOG.warn("Could not launch LightEdit folder " + root, e);
        ApplicationManager.getApplication().invokeLater(() -> {
          if (origin == null || !origin.isDisposed()) {
            Messages.showErrorDialog(origin, "LightEdit 창을 열 수 없습니다.\n" + e.getMessage(), "LightEdit");
          }
        });
      }
    });
    return true;
  }
}
