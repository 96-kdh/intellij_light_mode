package org.lighteditfolder;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** The folder LightEdit is currently browsing, plus recently used folders. */
@Service(Service.Level.APP)
@State(name = "LightFolderSettings", storages = @Storage("lightFolder.xml"))
public final class LightFolderSettings implements PersistentStateComponent<LightFolderSettings.Data> {
  private static final int MAX_RECENT = 10;

  public static final class Data {
    public String root;
    public List<String> recent = new ArrayList<>();
    public List<String> hideIgnoredFolders = new ArrayList<>();
    public List<FolderSession> windows = new ArrayList<>();
  }

  public static final class FolderSession {
    public String folder;
    public List<String> files = new ArrayList<>();
    public List<String> recentFiles = new ArrayList<>();
    public String selected;
    public boolean tree = true;
    public boolean changes;
    public int x, y, width, height;
    public boolean maximized;
  }

  synchronized @Nullable FolderSession session(Path root) {
    return data.windows.stream().filter(s -> s.folder != null && root.toString().equalsIgnoreCase(s.folder))
      .findFirst().orElse(null);
  }

  synchronized void put(FolderSession state) {
    data.windows.removeIf(s -> state.folder.equalsIgnoreCase(s.folder));
    data.windows.add(state);
  }

  static Path moved(Path path, Path old, Path next) {
    return path.startsWith(old) ? next.resolve(old.relativize(path)) : path;
  }

  private static String moved(@Nullable String value, Path old, Path next) {
    return value == null || value.isEmpty() ? value : moved(Path.of(value), old, next).toString();
  }

  synchronized void movePaths(Path old, Path next) {
    data.root = moved(data.root, old, next);
    data.recent.replaceAll(path -> moved(path, old, next));
    data.hideIgnoredFolders.replaceAll(path -> moved(path, old, next));
    for (var session : data.windows) {
      session.folder = moved(session.folder, old, next);
      session.selected = moved(session.selected, old, next);
      session.files.replaceAll(path -> moved(path, old, next));
      session.recentFiles.replaceAll(path -> moved(path, old, next));
    }
  }

  private Data data = new Data();

  synchronized boolean showsIgnored(Path folder) {
    return data.hideIgnoredFolders.stream().noneMatch(path -> folder.equals(Path.of(path)));
  }

  synchronized void setShowIgnored(Path folder, boolean show) {
    data.hideIgnoredFolders.removeIf(path -> folder.equals(Path.of(path)));
    if (!show) data.hideIgnoredFolders.add(folder.toString());
  }

  public static LightFolderSettings getInstance() {
    return ApplicationManager.getApplication().getService(LightFolderSettings.class);
  }

  public synchronized @Nullable Path getRoot() {
    if (data.root == null) return null;
    Path root = Path.of(data.root);
    return Files.isDirectory(root) ? root : null;
  }

  public synchronized void setRoot(@NotNull Path root) {
    data.root = root.toAbsolutePath().normalize().toString();
    remember(root);
  }

  synchronized void remember(@NotNull Path root) {
    String value = root.toAbsolutePath().normalize().toString();
    data.recent.remove(value);
    data.recent.add(0, value);
    while (data.recent.size() > MAX_RECENT) data.recent.remove(data.recent.size() - 1);
  }

  public synchronized @NotNull List<String> getRecent() {
    List<String> existing = new ArrayList<>();
    for (String path : data.recent) {
      if (Files.isDirectory(Path.of(path))) existing.add(path);
    }
    return existing;
  }

  @Override
  public synchronized @NotNull Data getState() {
    var snapshot = new Data();
    snapshot.root = data.root;
    snapshot.recent = new ArrayList<>(data.recent);
    snapshot.hideIgnoredFolders = new ArrayList<>(data.hideIgnoredFolders);
    snapshot.windows = new ArrayList<>(data.windows);
    return snapshot;
  }

  @Override
  public synchronized void loadState(@NotNull Data state) {
    data = state;
  }
}
