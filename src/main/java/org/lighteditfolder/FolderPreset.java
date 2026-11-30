package org.lighteditfolder;

import com.intellij.openapi.application.PathManager;
import java.io.IOException;
import java.nio.file.*;

final class FolderPreset {
  enum Value { Light, Standard }
  private FolderPreset() {}

  static boolean available() {
    return FolderWindows.shared() && Files.isRegularFile(WindowsInstallation.data().resolve("App/installation.xml"));
  }

  private static Path pending() { return PathManager.getConfigDir().resolveSibling("pending-preset.txt"); }

  static Value read() throws IOException {
    String text = Files.isRegularFile(pending()) ? Files.readString(pending()).trim() : WindowsInstallation.value("memoryPreset");
    return "Standard".equals(text) ? Value.Standard : Value.Light;
  }

  static void request(Value value) throws IOException {
    Path target = pending();
    Path temp = Files.createTempFile(target.getParent(), "lightedit-preset-", ".tmp");
    try {
      Files.writeString(temp, value.name());
      try { Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
      catch (AtomicMoveNotSupportedException e) { Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING); }
    } finally { Files.deleteIfExists(temp); }
  }
}
