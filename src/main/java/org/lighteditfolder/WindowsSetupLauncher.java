package org.lighteditfolder;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;

/** Starts the installation helper with Unicode IDE and user paths on Windows JBR 21. */
public final class WindowsSetupLauncher {
  public static void main(String[] args) throws Exception {
    if (args.length != 1) throw new IllegalArgumentException("Expected one encoded setup request");
    String[] values = new String(Base64.getDecoder().decode(args[0]), StandardCharsets.UTF_8).split("\0", -1);
    if (values.length < 5) throw new IllegalArgumentException("Incomplete setup request");
    Path ide = Path.of(values[0]);
    System.setProperty("idea.home.path", ide.toString());
    System.setProperty("jna.boot.library.path", ide.resolve("lib/jna").resolve(System.getProperty("os.arch")).toString());
    System.setProperty("lightedit.folder.appId", values[1]);
    if (!values[2].isEmpty()) System.setProperty("idea.system.path", values[2]);

    var urls = new ArrayList<URL>();
    urls.add(WindowsSetupLauncher.class.getProtectionDomain().getCodeSource().getLocation());
    try (var libs = Files.newDirectoryStream(ide.resolve("lib"), "*.jar")) {
      for (Path jar : libs) urls.add(jar.toUri().toURL());
    }
    // A platform-loader parent redirects our package to the bootstrap module, which has no IDE JARs.
    try (var loader = new URLClassLoader(urls.toArray(URL[]::new), null)) {
      Thread.currentThread().setContextClassLoader(loader);
      Class<?> helper = loader.loadClass("org.lighteditfolder.WindowsSetup");
      helper.getMethod("main", String[].class).invoke(null, (Object) Arrays.copyOfRange(values, 3, values.length));
    }
  }
}
