package org.lighteditfolder;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Feature preferences belong to this IDE profile. Window/session geometry is stored separately. */
@Service(Service.Level.APP)
@State(name = "LightEditFolderFeatures", storages = @Storage("lightFolderFeatures.xml"))
public final class FolderFeatures implements PersistentStateComponent<FolderFeatures.Data> {
  enum Search { NATIVE, QUICK, OPTIONS, OFF }
  enum Files { PATH, NAME, OFF }

  record Options(Search search, Files files, boolean tree, boolean changes, boolean gitStatus,
                 boolean showUnavailable, boolean wordCompletion, Set<String> disabledActions, Set<String> pinnedActions) {
    Options { disabledActions = Set.copyOf(disabledActions); pinnedActions = Set.copyOf(pinnedActions); }

    boolean allows(@Nullable String id) {
      if (id == null || protectedAction(id)) return true;
      return switch (id) {
        case "LightFolder.FindInFolder", "LightFolder.ReplaceInFolder" -> search != Search.OFF;
        case "LightFolder.GotoFile" -> files != Files.OFF;
        case "LightFolder.FolderTree" -> tree;
        default -> !disabledActions.contains(id);
      };
    }
  }

  public static final class Data {
    public Search search = Search.NATIVE;
    public Files files = Files.PATH;
    public boolean tree = true, changes = true, gitStatus = true, showUnavailable = true, wordCompletion = true;
    public List<String> disabledActions = new ArrayList<>();
    public List<String> pinnedActions = new ArrayList<>();
  }

  static final Options DEFAULT = new Options(Search.NATIVE, Files.PATH, true, true, true, true, true, Set.of(), Set.of());
  private volatile Options current = DEFAULT;

  static FolderFeatures get() { return ApplicationManager.getApplication().getService(FolderFeatures.class); }
  static Options options() { return get().current; }
  static boolean protectedAction(String id) { return id.equals("ShowSettings") || id.equals("LightFolder.Settings"); }

  void set(Options next) {
    Options previous = current;
    if (previous.equals(next)) return;
    current = next;
    if (previous.tree() == next.tree() && previous.changes() == next.changes() && previous.gitStatus() == next.gitStatus()) return;
    if (FolderWindows.shared()) {
      var windows = ApplicationManager.getApplication().getServiceIfCreated(FolderWindows.class);
      if (windows != null) windows.featuresChanged();
    } else if (previous.tree() != next.tree()) SidePanels.applyFeatures();
  }

  @Override public @NotNull Data getState() {
    Options value = current;
    var data = new Data();
    data.search = value.search(); data.files = value.files();
    data.tree = value.tree(); data.changes = value.changes(); data.gitStatus = value.gitStatus();
    data.showUnavailable = value.showUnavailable();
    data.wordCompletion = value.wordCompletion();
    data.disabledActions = new ArrayList<>(value.disabledActions().stream().sorted().toList());
    data.pinnedActions = new ArrayList<>(value.pinnedActions().stream().sorted().toList());
    return data;
  }

  @Override public void loadState(@NotNull Data data) {
    current = new Options(data.search == null ? Search.NATIVE : data.search, data.files == null ? Files.PATH : data.files,
      data.tree, data.changes, data.gitStatus, data.showUnavailable, data.wordCompletion,
      data.disabledActions == null ? Set.of() : Set.copyOf(data.disabledActions),
      data.pinnedActions == null ? Set.of() : Set.copyOf(data.pinnedActions));
  }
}
