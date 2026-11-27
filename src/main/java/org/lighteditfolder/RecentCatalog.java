package org.lighteditfolder;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.CapturingProcessHandler;
import com.intellij.ide.RecentProjectListActionProvider;
import com.intellij.ide.ReopenProjectAction;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.JDOMUtil;
import org.jdom.JDOMException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class RecentCatalog {
  record Entry(String name, Path folder) {}
  private static List<Entry> cached = List.of();
  private static long expires;

  private RecentCatalog() {}

  static synchronized void invalidate() { expires = 0; }

  // Action menus expand on the background update thread. Share the launcher's read-only MRU model.
  static synchronized List<Entry> entries() {
    long now = System.nanoTime();
    if (expires != 0 && now - expires < 0) return cached;
    Path launcher = FolderLauncher.executable();
    if (launcher != null) {
      try {
        var command = new GeneralCommandLine(launcher.toString(), "--list-recent").withCharset(StandardCharsets.UTF_8);
        var output = new CapturingProcessHandler(command).runProcess(3000);
        if (output.isTimeout() || output.getExitCode() != 0) throw new IOException("Recent project reader did not finish");
        var xml = JDOMUtil.load(output.getStdout());
        var entries = new ArrayList<Entry>();
        for (var item : xml.getChildren("project")) {
          entries.add(new Entry(item.getAttributeValue("name"), Path.of(item.getAttributeValue("path"))));
        }
        cached = List.copyOf(entries);
        expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        return cached;
      }
      catch (ExecutionException | IOException | JDOMException | InvalidPathException e) {
        Logger.getInstance(RecentCatalog.class).warn("Cannot read the shared LightEdit recent projects", e);
      }
    }
    // The plugin can also be installed without the Windows launcher.
    var nativeEntries = new LinkedHashMap<Path, Entry>();
    for (String path : LightFolderSettings.getInstance().getRecent()) {
      Path folder = Path.of(path);
      nativeEntries.put(folder, new Entry(folder.getFileName() == null ? path : folder.getFileName().toString(), folder));
    }
    for (AnAction action : RecentProjectListActionProvider.getInstance().getActions(false)) {
      if (action instanceof ReopenProjectAction recent) {
        try {
          Path folder = Path.of(recent.getProjectPath());
          nativeEntries.putIfAbsent(folder, new Entry(recent.getProjectNameToDisplay(), folder));
        }
        catch (InvalidPathException ignored) { }
      }
    }
    if (!nativeEntries.isEmpty() || cached.isEmpty()) cached = List.copyOf(nativeEntries.values());
    expires = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
    return cached;
  }
}
