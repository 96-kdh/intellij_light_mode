package org.lighteditfolder;

import com.intellij.ide.CliResult;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ApplicationStarter;
import com.intellij.openapi.application.WriteIntentReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.ui.Messages;
import kotlin.coroutines.Continuation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Uses IDEA's own single-instance command transport for both cold and warm activation. */
public final class FolderStarter implements ApplicationStarter {
  @Override public String getCommandName() { return "lightedit-folders"; }
  @Override public boolean isHeadless() { return false; }
  @Override public boolean canProcessExternalCommandLine() { return true; }
  @Override public int getRequiredModality() { return ApplicationStarter.NON_MODAL; }

  @Override public void main(@NotNull List<String> args) {
    var app = ApplicationManager.getApplication();
    app.invokeLater(() -> {
      CliResult result = dispatch(args, null);
      if (result.exitCode() != 0) {
        Messages.showErrorDialog(result.message(), "LightEdit");
        if (FolderWindows.shared() && !FolderWindows.get().hasWindows()) app.exit();
      }
    });
  }

  @Override public @NotNull Object processExternalCommandLine(@NotNull List<String> args, @Nullable String cwd,
                                                              @NotNull Continuation<? super CliResult> continuation) {
    return dispatch(args, cwd);
  }

  private static CliResult dispatch(List<String> args, String cwd) {
    try {
      if (!FolderWindows.shared()) throw new IOException("Use the LightEdit launcher to open the shared profile.");
      var folders = new ArrayList<Path>();
      for (String arg : args.subList(1, args.size())) {
        Path path = Path.of(arg);
        if (!path.isAbsolute() && cwd != null) path = Path.of(cwd).resolve(path);
        folders.add(path);
      }
      if (folders.isEmpty()) WriteIntentReadAction.run((Runnable)FolderWelcomeProvider::showWelcome);
      else openFolders(folders);
      return new CliResult(0, null);
    }
    catch (Exception e) {
      Logger.getInstance(FolderStarter.class).warn("LightEdit folder activation failed", e);
      return new CliResult(1, e.toString());
    }
  }

  static void openFolders(List<Path> paths) throws IOException {
    var roots = new LinkedHashSet<Path>();
    for (Path path : paths) {
      Path real = path.toRealPath();
      if (!Files.isDirectory(real)) throw new IOException("Folder not found: " + path);
      roots.add(real);
    }
    WriteIntentReadAction.run((Runnable)() -> {
      roots.forEach(FolderWindows.get()::open);
      FolderWelcomeProvider.dismiss();
    });
  }
}
