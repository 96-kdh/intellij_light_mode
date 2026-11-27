package org.lighteditfolder;

import com.intellij.ide.startup.StartupActionScriptManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.zip.ZipFile;

/** Uses the installed IDE's startup queue when a profile already has the plugin loaded. */
public final class WindowsSetup {
  private static final String VERSIONED_JAR = "lightedit-folder-\\d+\\.\\d+\\.\\d+\\.jar";

  public static void main(String[] args) throws Exception {
    if (args.length == 2 && args[0].equals("shortcut")) {
      WindowsIdentity.setShortcutId(Path.of(args[1]));
      return;
    }
    if ((args.length != 3 && args.length != 4) || !args[0].equals("stage"))
      throw new IllegalArgumentException("shortcut <lnk> | stage <zip> <plugins> [prior-queued-jar]");
    Path archive = Path.of(args[1]);
    Path plugins = Path.of(args[2]);
    String name = archive.getFileName().toString().replaceFirst("\\.zip$", ".jar");
    String folder = "lightedit-folder/lib/";
    try (var zip = new ZipFile(archive.toFile())) {
      if (zip.getEntry(folder + name) == null) throw new IllegalArgumentException("Missing plugin JAR in " + archive);
    }
    var commands = new ArrayList<StartupActionScriptManager.ActionCommand>();
    commands.add(new StartupActionScriptManager.UnzipCommand(archive, plugins));
    Path lib = plugins.resolve(folder);
    if (Files.isDirectory(lib)) {
      try (var jars = Files.list(lib)) {
        jars.filter(path -> !path.getFileName().toString().equals(name)
          && path.getFileName().toString().matches(VERSIONED_JAR))
          .forEach(path -> commands.add(new StartupActionScriptManager.DeleteCommand(path)));
      }
    }
    if (args.length == 4) {
      String prior = args[3];
      if (!prior.matches(VERSIONED_JAR)) throw new IllegalArgumentException("Unexpected queued JAR name");
      if (!prior.equals(name)) commands.add(new StartupActionScriptManager.DeleteCommand(lib.resolve(prior)));
    }
    StartupActionScriptManager.addActionCommands(commands);
  }
}
