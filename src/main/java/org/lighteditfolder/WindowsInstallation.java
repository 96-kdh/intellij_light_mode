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
    return Path.of(System.getenv("LOCALAPPDATA"), "LightEditWindows");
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

  static String appId() {
    String id = System.getProperty("lightedit.folder.appId");
    if (id == null) id = value("appId");
    return id != null && id.matches("[A-Za-z0-9._-]{1,128}") ? id : DEFAULT_APP_ID;
  }
}
