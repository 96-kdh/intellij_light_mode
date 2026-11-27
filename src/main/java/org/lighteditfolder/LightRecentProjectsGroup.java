package org.lighteditfolder;

import com.intellij.ide.lightEdit.LightEdit;
import com.intellij.ide.lightEdit.LightEditCompatible;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.ui.Messages;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;

/** The registered File > Recent Projects group. Full project windows keep the original group contents. */
public final class LightRecentProjectsGroup extends DefaultActionGroup implements LightEditCompatible {
  @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }

  @Override public AnAction @NotNull [] getChildren(@Nullable AnActionEvent event) {
    if (event == null || !LightEdit.owns(event.getProject())) return super.getChildren(event);
    var actions = new ArrayList<AnAction>();
    var entries = RecentCatalog.entries();
    var names = new HashMap<String, Integer>();
    for (var entry : entries) names.merge(entry.name(), 1, Integer::sum);
    for (var entry : entries) {
      String label = names.get(entry.name()) > 1 ? entry.name() + " — " + entry.folder() : entry.name();
      actions.add(new OpenRecent(entry, label));
    }
    if (FolderLauncher.executable() != null) {
      if (!actions.isEmpty()) actions.add(Separator.create());
      actions.add(new ShowProjects());
    }
    return actions.toArray(AnAction.EMPTY_ARRAY);
  }

  private static final class OpenRecent extends LightFolderAction {
    private final RecentCatalog.Entry entry;
    OpenRecent(RecentCatalog.Entry entry, String label) {
      super(true);
      this.entry = entry;
      getTemplatePresentation().setText(label, false);
      getTemplatePresentation().setDescription(entry.folder().toString());
    }
    @Override public void actionPerformed(@NotNull AnActionEvent event) {
      if (!Files.isDirectory(entry.folder())) {
        Messages.showInfoMessage(event.getProject(), entry.folder().toString(), "폴더를 찾을 수 없습니다");
        return;
      }
      OpenFolderAction.openAndShowTree(event.getProject(), entry.folder());
    }
  }

  private static final class ShowProjects extends LightFolderAction {
    ShowProjects() { super(true); getTemplatePresentation().setText("All Projects…", false); }
    @Override public void actionPerformed(@NotNull AnActionEvent event) {
      FolderLauncher.openIfInstalled(event.getProject(), null);
    }
  }
}
