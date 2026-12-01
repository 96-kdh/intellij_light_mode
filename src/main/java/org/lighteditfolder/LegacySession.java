package org.lighteditfolder;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import org.jdom.Element;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/** Imports 0.4's native LightEdit tabs on the first visit to a folder. */
final class LegacySession {
  private LegacySession() {}

  static String key(Path root) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(root.toString().toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash, 0, 8);
    }
    catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
  }

  static Path data() {
    return WindowsInstallation.data();
  }

  static void record(Path folder) {
    try {
      Path markers = Files.createDirectories(data().resolve("Recent"));
      Path marker = markers.resolve(key(folder) + ".txt");
      if (Files.isRegularFile(marker)) Files.setLastModifiedTime(marker, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
      else {
        Path temp = Files.createTempFile(markers, "recent-", ".tmp");
        try {
          Files.writeString(temp, folder.toString());
          Files.move(temp, marker, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
      }
      Files.deleteIfExists(markers.resolve(key(folder) + ".hidden"));
      RecentCatalog.invalidate();
    } catch (IOException e) { Logger.getInstance(LegacySession.class).warn("Cannot record recent folder", e); }
  }

  static void hideRecent(Path folder) throws IOException {
    Path markers = Files.createDirectories(data().resolve("Recent"));
    Files.writeString(markers.resolve(key(folder) + ".hidden"), folder.toString());
    RecentCatalog.invalidate();
  }

  static LightFolderSettings.FolderSession read(Path root) {
    var result = new LightFolderSettings.FolderSession();
    result.folder = root.toString();
    String version = WindowsInstallation.value("profileVersion");
    if (version == null) version = WindowsInstallation.value("ideVersion");
    String config = WindowsInstallation.value("normalConfig");
    var oldOptions = new java.util.ArrayList<Path>();
    if (version != null) oldOptions.add(data().resolve(version).resolve(key(root)).resolve("config/options"));
    if (config != null) oldOptions.add(Path.of(config).resolve("options"));
    for (Path options : oldOptions) {
      try {
        Element state = option(options.resolve("lightFolder.xml"), "root");
        if (state == null || !root.equals(Path.of(state.getAttributeValue("value")).toAbsolutePath().normalize())) continue;
        Element files = option(options.resolve("lightEdit.xml"), "sessionFiles");
        if (files != null && files.getChild("list") != null) {
          for (Element item : files.getChild("list").getChildren("option")) {
            String url = item.getAttributeValue("value");
            if (url != null && url.startsWith("file://")) result.files.add(Path.of(VfsUtilCore.urlToPath(url)).toString());
          }
        }
        break;
      } catch (Exception e) { Logger.getInstance(LegacySession.class).warn("Cannot import old LightEdit tabs", e); }
    }
    if (result.files.isEmpty()) {
      for (String name : List.of("README.md", "TODOS.md", "AGENTS.md", "CLAUDE.md")) {
        if (Files.isRegularFile(root.resolve(name))) { result.files.add(root.resolve(name).toString()); break; }
      }
    }
    return result;
  }

  private static Element option(Path file, String name) throws Exception {
    if (!Files.isRegularFile(file)) return null;
    for (Element component : JDOMUtil.load(file).getChildren("component")) {
      for (Element option : component.getChildren("option")) if (name.equals(option.getAttributeValue("name"))) return option;
    }
    return null;
  }
}
