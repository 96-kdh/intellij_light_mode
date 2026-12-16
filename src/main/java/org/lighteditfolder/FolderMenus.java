package org.lighteditfolder;

import com.intellij.openapi.actionSystem.*;
import com.intellij.ide.DataManager;
import com.intellij.openapi.actionSystem.impl.ActualActionUiKind;
import com.intellij.openapi.actionSystem.impl.PresentationFactory;
import com.intellij.openapi.actionSystem.impl.Utils;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.ui.Messages;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import javax.swing.event.MenuEvent;
import javax.swing.event.MenuListener;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;

final class FolderMenus {
  private FolderMenus() {}

  static JMenuBar create(FolderWindow window) {
    var bar = new JMenuBar();
    JMenu file = menu(bar, "File"), edit = menu(bar, "Edit"), view = menu(bar, "View");
    item(file, "New File…", () -> window.newOrSaveAs(false));
    featureItem(file, "Open…", "OpenFile", window::choose);
    var files = new JMenu("Recent Files");
    files.addMenuListener(new MenuListener() {
      @Override public void menuSelected(MenuEvent e) {
        files.removeAll();
        for (var path : window.recentFiles()) item(files, path.toString(), () -> window.open(path, -1, 0));
      }
      @Override public void menuDeselected(MenuEvent e) {}
      @Override public void menuCanceled(MenuEvent e) {}
    });
    file.add(files);
    var recent = new JMenu("Recent Projects");
    recent.addMenuListener(new MenuListener() {
      @Override public void menuSelected(MenuEvent event) {
        recent.removeAll();
        var loading = new JMenuItem("Loading…");
        loading.setEnabled(false);
        recent.add(loading);
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
          var entries = RecentCatalog.entries();
          ApplicationManager.getApplication().invokeLater(() -> {
            if (!window.frame.isDisplayable()) return;
            recent.removeAll();
            var names = new HashMap<String, Integer>();
            for (var entry : entries) names.merge(entry.name(), 1, Integer::sum);
            for (var entry : entries) {
              String text = names.get(entry.name()) > 1 ? entry.name() + " — " + entry.folder() : entry.name();
              JMenuItem project = item(recent, text, () -> {
                if (Files.isDirectory(entry.folder())) FolderWindows.get().open(entry.folder());
                else Messages.showInfoMessage(window.panel, entry.folder().toString(), "폴더를 찾을 수 없습니다");
              });
              project.setToolTipText(entry.folder().toString());
            }
            if (!entries.isEmpty()) recent.addSeparator();
            item(recent, "All Projects…", () -> FolderLauncher.openIfInstalled(window.project, null));
            recent.getPopupMenu().pack();
          });
        });
      }
      @Override public void menuDeselected(MenuEvent e) {}
      @Override public void menuCanceled(MenuEvent e) {}
    });
    file.add(recent);
    file.addSeparator();
    featureItem(file, "Save", "SaveAll", window::saveSelected);
    item(file, "Save As…", () -> window.newOrSaveAs(true));
    item(file, "Open File in Project…", window::openInProject);
    item(file, "LightEdit Folder Settings…", () -> FolderSettingsAction.open(window.project));
    file.addSeparator();
    featureItem(file, "Close Tab", "CloseContent", window::closeSelected);
    item(file, "Close Window", () -> FolderWindows.get().close(window));
    for (String[] pair : List.of(new String[]{"Undo", "$Undo"}, new String[]{"Redo", "$Redo"}, new String[]{"Cut", "$Cut"},
        new String[]{"Copy", "$Copy"}, new String[]{"Paste", "$Paste"}, new String[]{"Select All", "$SelectAll"})) {
      featureItem(edit, pair[0], pair[1], window);
    }
    edit.addSeparator();
    featureItem(edit, "Basic Completion", "CodeCompletion", window);
    featureItem(view, "Folder Tree", "LightFolder.FolderTree", window);
    featureItem(view, "Go to File…", "LightFolder.GotoFile", window);
    featureItem(view, "Find in Folder…", "LightFolder.FindInFolder", window);
    featureItem(view, "Replace in Folder…", "LightFolder.ReplaceInFolder", window);
    featureItem(view, "Find Action…", "GotoAction", window);
    for (ActionGroup group : List.of(FolderIdeMenus.git(window), FolderIdeMenus.catalog())) {
      JMenu section = menu(bar, group.getTemplatePresentation().getText());
      var presentations = new PresentationFactory();
      section.addMenuListener(new MenuListener() {
        @Override public void menuSelected(MenuEvent event) {
          // Use the selection in this folder window whenever the menu opens.
          var context = DataManager.getInstance().getDataContext(window.actionTarget());
          Utils.INSTANCE.fillMenu$intellij_platform_ide_impl(new ActualActionUiKind.Menu(section, true), group, true,
            presentations, context, ActionPlaces.MAIN_MENU, null, () -> !section.isSelected());
        }
        @Override public void menuDeselected(MenuEvent event) {}
        @Override public void menuCanceled(MenuEvent event) {}
      });
    }
    return bar;
  }

  /** The stock LightEdit frame constructs some File actions privately in this platform version. */
  static AnAction forNativeMenu(AnAction original) {
    String kind = original.getClass().getSimpleName();
    String id = ActionManager.getInstance().getId(original);
    if (!List.of("LightEditNewFileAction", "LightEditSaveAsAction", "LightEditExitAction", "LightEditReloadFileAction", "LightEditOpenFileInProjectAction").contains(kind)
        && !"SaveAll".equals(id)) return original;
    var action = new LightFolderAction(true) {
      @Override public void update(@NotNull AnActionEvent e) {
        super.update(e);
        if ("SaveAll".equals(id) && !FolderFeatures.options().allows(id)) e.getPresentation().setEnabled(false);
      }
      @Override public void actionPerformed(@NotNull AnActionEvent e) {
        FolderWindow window = FolderWindows.context(e);
        if (window == null) return;
        switch (kind) {
          case "LightEditNewFileAction" -> window.newOrSaveAs(false);
          case "LightEditSaveAsAction" -> window.newOrSaveAs(true);
          case "LightEditExitAction" -> FolderWindows.get().close(window);
          case "LightEditReloadFileAction" -> window.runAction("ReloadFromDisk");
          case "LightEditOpenFileInProjectAction" -> window.openInProject();
          default -> { if (FolderFeatures.options().allows("SaveAll")) window.saveSelected(); }
        }
      }
    };
    action.getTemplatePresentation().copyFrom(original.getTemplatePresentation());
    return action;
  }

  private static JMenu menu(JMenuBar bar, String text) {
    var m = new JMenu(text);
    m.setMnemonic(text.charAt(0));
    bar.add(m);
    return m;
  }

  private static JMenuItem item(JMenu menu, String text, Runnable action) {
    var item = new JMenuItem(text);
    item.addActionListener(e -> ApplicationManager.getApplication().invokeLater(action));
    menu.add(item);
    return item;
  }

  private static void featureItem(JMenu menu, String text, String id, FolderWindow window) {
    featureItem(menu, text, id, () -> window.runAction(id));
  }

  private static void featureItem(JMenu menu, String text, String id, Runnable command) {
    var entry = item(menu, text, () -> { if (FolderFeatures.options().allows(id)) command.run(); });
    menu.addMenuListener(new MenuListener() {
      @Override public void menuSelected(MenuEvent e) { entry.setEnabled(FolderFeatures.options().allows(id)); }
      @Override public void menuDeselected(MenuEvent e) {}
      @Override public void menuCanceled(MenuEvent e) {}
    });
  }
}
