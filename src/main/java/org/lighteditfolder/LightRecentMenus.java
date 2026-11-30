package org.lighteditfolder;

import com.intellij.ide.lightEdit.LightEditCompatible;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.DumbAware;
import com.intellij.platform.ide.menu.IdeJMenuBar;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JFrame;
import javax.swing.Timer;
import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Field;
import java.util.Arrays;

/** The pinned build also creates a private File menu for LightEdit, independently of the main hamburger menu. */
final class LightRecentMenus {
  private static final String COMBINED = "com.intellij.ide.lightEdit.menuBar.LightEditRecentFileActionGroup";
  private static final String HEADER = "com.intellij.openapi.wm.impl.customFrameDecorations.header.";
  private static final Logger LOG = Logger.getInstance(LightRecentMenus.class);

  private LightRecentMenus() {}

  static void install(JFrame frame) {
    if (frame != null) install(frame, 0);
  }

  private static void install(JFrame frame, int attempt) {
    if (!frame.isDisplayable()) return;
    try {
      if (visit(frame.getRootPane())) {
        LOG.info("Installed the LightEdit Recent Projects menu");
        return;
      }
    }
    catch (ReflectiveOperationException | RuntimeException e) {
      LOG.warn("Cannot adapt the private LightEdit menu on this platform build", e);
      return;
    }
    if (attempt == 6) {
      LOG.info("No private LightEdit menu found; the registered Recent Projects group is active");
      return;
    }
    Timer timer = new Timer(200, e -> install(frame, attempt + 1));
    timer.setRepeats(false);
    timer.start();
  }

  private static boolean visit(Component component) throws ReflectiveOperationException {
    String type = component.getClass().getName();
    if (component instanceof IdeJMenuBar bar && adapt(bar)) return true;
    // 252 removes the compact header's menu bar from the component tree while it is collapsed.
    if (type.equals(HEADER + "toolbar.ToolbarFrameHeader") || type.equals(HEADER + "MenuFrameHeader")) {
      Field field = component.getClass().getDeclaredField(type.endsWith("ToolbarFrameHeader") ? "ideMenuBar" : "ideMenu");
      field.setAccessible(true);
      if (field.get(component) instanceof IdeJMenuBar bar && adapt(bar)) return true;
    }
    if (component instanceof Container parent) {
      for (Component child : parent.getComponents()) if (visit(child)) return true;
    }
    return false;
  }

  private static boolean adapt(IdeJMenuBar bar) throws ReflectiveOperationException {
    Field field = IdeJMenuBar.class.getDeclaredField("customMenuGroup");
    field.setAccessible(true);
    if (!(field.get(bar) instanceof DefaultActionGroup root)) return false;
    AnAction recent = ActionManager.getInstance().getAction("$LRU");
    if (!(recent instanceof LightRecentProjectsGroup)) return false;
    if (Arrays.stream(root.getChildActionsOrStubs()).noneMatch(FolderIdeMenus::isCatalog)) {
      if (FolderWindows.shared()) root.add(FolderIdeMenus.git(null));
      root.add(FolderIdeMenus.catalog());
    }
    for (AnAction top : root.getChildActionsOrStubs()) {
      if (!(top instanceof DefaultActionGroup fileMenu)) continue;
      if (FolderWindows.shared()) {
        for (AnAction child : fileMenu.getChildActionsOrStubs()) {
          AnAction adapted = FolderMenus.forNativeMenu(child);
          if (adapted != child) fileMenu.replaceAction(child, adapted);
        }
      }
      for (AnAction child : fileMenu.getChildActionsOrStubs()) {
        if (child instanceof RecentSections) return true;
        if (child instanceof ActionGroup original && child.getClass().getName().equals(COMBINED)) {
          AnAction settings = ActionManager.getInstance().getAction("LightFolder.Settings");
          if (settings != null && Arrays.stream(fileMenu.getChildActionsOrStubs()).noneMatch(a -> a == settings)) fileMenu.add(settings);
          return fileMenu.replaceAction(original, new RecentSections(original, recent));
        }
      }
    }
    return false;
  }

  private static final class RecentSections extends DefaultActionGroup implements LightEditCompatible {
    RecentSections(ActionGroup original, AnAction projects) {
      add(new RecentFiles(original));
      add(projects);
    }
  }

  /** Keep the native recent-file actions, including IDEA's own file types and editing behavior. */
  private static final class RecentFiles extends ActionGroup implements DumbAware, LightEditCompatible {
    private final ActionGroup original;
    RecentFiles(ActionGroup original) {
      this.original = original;
      getTemplatePresentation().copyFrom(original.getTemplatePresentation());
      setPopup(true);
    }
    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return FolderWindows.shared() ? ActionUpdateThread.EDT : ActionUpdateThread.BGT; }
    @Override public AnAction @NotNull [] getChildren(@Nullable AnActionEvent event) {
      FolderWindow window = event == null ? null : FolderWindows.context(event);
      if (window != null) {
        return window.recentFiles().stream().map(path -> {
          var action = new LightFolderAction(true) {
            @Override public void actionPerformed(@NotNull AnActionEvent e) { window.open(path, -1, 0); }
          };
          action.getTemplatePresentation().setText(path.toString(), false);
          return action;
        }).toArray(AnAction[]::new);
      }
      return Arrays.stream(original.getChildren(event)).filter(a -> a.getClass().getName().equals(COMBINED + "$OpenFileAction"))
        .toArray(AnAction[]::new);
    }
  }
}
