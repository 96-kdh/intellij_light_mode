package org.lighteditfolder;

import com.intellij.icons.AllIcons;
import com.intellij.ide.lightEdit.LightEditCompatible;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Menu content is requested when its submenu opens. The platform still updates and executes native actions. */
final class FolderIdeMenus {
  private FolderIdeMenus() {}

  static ActionGroup catalog() {
    return new Catalog(null);
  }
  static boolean isCatalog(AnAction action) { return action instanceof Catalog; }

  static ActionGroup git(@Nullable FolderWindow bound) {
    return new GitMenu(bound);
  }

  static boolean compatible(AnAction action) {
    while (action instanceof AnActionWrapper wrapper) action = wrapper.getDelegate();
    return action instanceof LightEditCompatible || (action instanceof ActionGroup && action.isDumbAware());
  }

  private static AnAction unavailable(String name, String reason, @Nullable AnAction original) {
    var item = new LightFolderAction(true) {
      @Override public void update(@NotNull AnActionEvent e) { e.getPresentation().setEnabled(false); }
      @Override public void actionPerformed(@NotNull AnActionEvent e) {}
    };
    var presentation = item.getTemplatePresentation();
    if (original != null) {
      presentation.copyFrom(original.getTemplatePresentation());
      item.copyShortcutFrom(original);
    }
    presentation.setText(name + "  ·  " + reason, false);
    presentation.setDescription(reason);
    return item;
  }

  private static final class Catalog extends ActionGroup implements DumbAware, LightEditCompatible {
    private final @Nullable ActionGroup source;
    Catalog(@Nullable ActionGroup source) {
      this.source = source;
      if (source != null) getTemplatePresentation().copyFrom(source.getTemplatePresentation());
      else getTemplatePresentation().setText("IDE Menus", false);
      setPopup(source == null || source.isPopup());
      getTemplatePresentation().setHideGroupIfEmpty(false);
      getTemplatePresentation().setDisableGroupIfEmpty(false);
    }
    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }

    @Override public AnAction @NotNull [] getChildren(@Nullable AnActionEvent e) {
      if (e == null) return EMPTY_ARRAY;
      var group = source != null ? source : (ActionGroup)ActionManager.getInstance().getAction("MainMenu");
      if (group == null) return EMPTY_ARRAY;
      var items = new ArrayList<AnAction>();
      var options = FolderFeatures.options();
      if (source == null && !options.pinnedActions().isEmpty()) {
        var pins = DefaultActionGroup.createPopupGroup(() -> "고정한 명령");
        for (String id : options.pinnedActions().stream().sorted().toList()) {
          AnAction pinned = ActionManager.getInstance().getAction(id);
          if (pinned != null && options.allows(id) && compatible(pinned)) pins.add(pinned);
        }
        if (pins.getChildrenCount() > 0) { items.add(pins); items.add(Separator.create()); }
      }
      for (AnAction child : e.getUpdateSession().children(group)) {
        if (child instanceof Catalog || child instanceof GitMenu) continue;
        if (child instanceof Separator) { items.add(child); continue; }
        String name = child.getTemplatePresentation().getText();
        if (!options.allows(FolderActionPolicy.id(child))) {
          if (options.showUnavailable() && name != null && !name.isBlank()) items.add(unavailable(name, "LightEdit 설정에서 꺼짐", child));
        } else if (!compatible(child)) {
          if (options.showUnavailable() && name != null && !name.isBlank()) items.add(unavailable(name, "LightEdit 기본 실행 제한", child));
        } else if (child instanceof ActionGroup subgroup && !child.getTemplatePresentation().isPerformGroup()) {
          // Dynamic groups can require their own context or initialize their children during update.
          var presentation = e.getUpdateSession().presentation(child);
          if (!(subgroup instanceof DefaultActionGroup) && !presentation.isEnabledAndVisible()) {
            if (options.showUnavailable() && subgroup.isPopup() && name != null && !name.isBlank())
              items.add(unavailable(name, "현재 선택에서 사용할 수 없음", child));
          } else {
            var section = new Catalog(subgroup);
            if (presentation.getText() != null) section.getTemplatePresentation().setText(presentation.getText(), false);
            items.add(section);
          }
        } else {
          items.add(child);
        }
      }
      return items.toArray(EMPTY_ARRAY);
    }
  }

  private static final class GitMenu extends ActionGroup implements DumbAware, LightEditCompatible {
    private final @Nullable FolderWindow bound;
    GitMenu(@Nullable FolderWindow bound) { super("Git", true); this.bound = bound; }
    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
    @Override public AnAction @NotNull [] getChildren(@Nullable AnActionEvent e) {
      FolderWindow window = bound != null ? bound : e == null ? null : FolderWindows.context(e);
      if (window == null || window.isClosed()) return EMPTY_ARRAY;
      var items = new ArrayList<AnAction>();
      VirtualFile file = e == null ? null : e.getData(CommonDataKeys.VIRTUAL_FILE);
      if (file == null) file = window.selectedFile();
      Path path = file == null || file.isDirectory() || !file.isInLocalFileSystem() ? null : file.toNioPath();
      items.add(Separator.create(window.git.label()));
      if (FolderFeatures.options().changes()) items.add(TreeFileActions.action("Local Changes", AllIcons.Toolwindows.ToolWindowChanges, window::showChanges));
      if (e != null && e.getData(GitChangesPanel.SELECTION) != null) {
        items.add(TreeFileActions.action("Show Diff", AllIcons.Actions.Diff, window::focusChangeDiff));
      } else if (window.git.availableFor(path)) {
        items.add(TreeFileActions.action("Compare with HEAD…", AllIcons.Actions.Diff, () -> window.git.compare(path)));
      } else {
        items.add(unavailable("Compare with HEAD…", path == null ? "저장소 파일을 선택하세요" : window.git.detail(), null));
      }
      if (FolderFeatures.options().gitStatus() || FolderFeatures.options().changes())
        items.add(TreeFileActions.action("Refresh Git Status", AllIcons.Actions.Refresh, window.git::refresh));
      items.add(Separator.create());
      var manager = ActionManager.getInstance();
      for (String id : List.of("Git.Branches", "CheckinProject", "Vcs.Push")) {
        AnAction action = manager.getAction(id);
        if (action != null && compatible(action) && FolderFeatures.options().allows(id)) items.add(action);
        else if (action != null && FolderFeatures.options().showUnavailable()) items.add(unavailable(action.getTemplatePresentation().getText(), "LightEdit 기본 실행 제한", action));
      }
      return items.toArray(EMPTY_ARRAY);
    }
  }
}
