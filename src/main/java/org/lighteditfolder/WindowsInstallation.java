package org.lighteditfolder;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.JDOMUtil;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;

final class WindowsInstallation {
  static final String DEFAULT_APP_ID = "LightEditFolder.Editor";

  private WindowsInstallation() {}

  static Path data() {
    String shared = System.getenv("LIGHTEDIT_WINDOWS_DATA");
    if (Boolean.getBoolean("lightedit.folder.shared") && shared != null && !shared.isBlank()) return Path.of(shared);
    String local = System.getenv("LOCALAPPDATA");
    return local == null ? Path.of(System.getProperty("user.home"), "AppData", "Local", "LightEditWindows")
                         : Path.of(local, "LightEditWindows");
  }

  static @Nullable String value(String key) {
    Path file = data().resolve("App/installation.xml");
    if (!Files.isRegularFile(file)) return null;
    try { return JDOMUtil.load(file).getChildText(key); }
    catch (Exception e) {
      Logger.getInstance(WindowsInstallation.class).warn("Cannot read LightEdit installation settings", e);
      return null;
    }
  }

  static Path app() {
    String dir = value("installDir");
    return dir == null ? data().resolve("App") : Path.of(dir);
  }

  static boolean quickStart() { return Files.isRegularFile(data().resolve("User/quick-start")); }

  static void setQuickStart(boolean quick) throws java.io.IOException {
    Path file = data().resolve("User/quick-start");
    if (quick) {
      Files.createDirectories(file.getParent());
      Files.write(file, new byte[0]);
    } else Files.deleteIfExists(file);
  }

  static Path shellIcon(Path launcher) {
    String name = value("shellIcon");
    if (name != null && name.matches("badge-[0-9a-f]{16}\\.ico")) {
      Path icon = launcher.resolveSibling("window-icons").resolve(name);
      if (Files.isRegularFile(icon)) return icon;
    }
    Path legacy = launcher.resolveSibling("LightEdit-corner.ico");
    return Files.isRegularFile(legacy) ? legacy : launcher;
  }

  static String appId() {
    String id = System.getProperty("lightedit.folder.appId");
    if (id == null) id = value("appId");
    return id != null && id.matches("[A-Za-z0-9._-]{1,128}") ? id : DEFAULT_APP_ID;
  }
}
