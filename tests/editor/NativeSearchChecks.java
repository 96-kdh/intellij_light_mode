package lighteditfixture;

import com.intellij.ide.IdeEventQueue;
import com.intellij.ide.ui.UISettings;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.find.FindManager;
import com.intellij.find.FindModel;
import com.intellij.find.impl.FindPopupItem;
import com.intellij.find.impl.FindPopupPanel;
import com.intellij.find.impl.FindPopupScopeUI;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.project.ex.ProjectManagerEx;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.*;
import java.util.List;
import java.util.*;
import static lighteditfixture.FixtureCommand.*;

/** Exercises actual keystrokes on the three fixture frames and the controls of IDEA's find panel. */
final class NativeSearchChecks {
  private static final int SEARCH_MODS = KeyEvent.CTRL_DOWN_MASK | KeyEvent.SHIFT_DOWN_MASK;
  private static final String TOKEN = "lantern-7492";
  private static final String REPLACEMENT = "orchid-5836";

  private static void key(Component target, int code, int modifiers) {
    IdeEventQueue.getInstance().dispatchEvent(new KeyEvent(target, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), modifiers, code, KeyEvent.CHAR_UNDEFINED));
    IdeEventQueue.getInstance().dispatchEvent(new KeyEvent(target, KeyEvent.KEY_RELEASED, System.currentTimeMillis(), modifiers, code, KeyEvent.CHAR_UNDEFINED));
  }

  private static Object dialog(JFrame owner) {
    for (Window w : Window.getWindows()) {
      if (w instanceof JDialog d && d.isShowing()) {
        var found = DialogWrapper.findInstance(d.getContentPane());
        if (found != null && found.getClass().getName().endsWith(".NativeFolderSearch") && d.getOwner() == owner) return found;
      }
    }
    return null;
  }

  private static Object open(Object w, boolean replace) throws Exception {
    return open(w, replace ? KeyEvent.VK_R : KeyEvent.VK_F, SEARCH_MODS);
  }

  private static Object open(Object w, int code, int modifiers) throws Exception {
    var frame = (JFrame)field(w, "frame");
    ui(() -> { call(w, "activate"); ((Component)call(w, "actionTarget")).requestFocusInWindow(); return null; });
    await("Fixture frame did not gain focus", frame::isActive);
    ui(() -> { key((Component)call(w, "actionTarget"), code, modifiers); return null; });
    await("Shortcut did not open the native popup on " + frame.getTitle(), () -> dialog(frame) != null);
    return ui(() -> dialog(frame));
  }

  private static Document document(Path file) {
    return FileDocumentManager.getInstance().getDocument(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file));
  }

  private static void type(Object dialog, String text) throws Exception {
    ui(() -> { ((JTextArea)field(dialog, "query")).setText(text); return null; });
  }

  private static void checkIgnoredReplace(Object window, Path root) throws Exception {
    Path allowed = Files.writeString(root.resolve("replace-scope.txt"), IgnoredTreeChecks.SAVED);
    Path ignored = root.resolve(".env.local");
    Object popup = open(window, true);
    type(popup, IgnoredTreeChecks.SAVED);
    var results = (JTable)field(popup, "results");
    var panel = field(popup, "panel");
    var replaceAll = (JButton)field(panel, "myReplaceAllButton");
    ui(() -> { ((JTextArea)field(panel, "myReplaceComponent")).setText(REPLACEMENT); return null; });
    await("Replace in Files included the visible ignored file", () -> replaceAll.isEnabled() && results.getRowCount() == 1 &&
      ((FindPopupItem)results.getValueAt(0, 0)).getUsage().getMergedInfos()[0].getVirtualFile().toNioPath().equals(allowed));
    ui(() -> { replaceAll.doClick(); return null; });
    await("Replace All did not update the allowed file", () -> Files.readString(allowed).equals(REPLACEMENT));
    if (!Files.readString(ignored).equals(IgnoredTreeChecks.SAVED) || !ui(() -> document(ignored).getText().equals(IgnoredTreeChecks.SAVED)))
      throw new AssertionError("Replace All edited an ignored file shown in the tree");
  }

  static void run(Path fixture, List<Path> folders, Map<Path,Object> windows, Path saved) throws Exception {
    var first = windows.get(folders.get(0));
    var second = windows.get(folders.get(1));
    var project = (Project)field(first, "project");
    var names = new ArrayList<Path>();
    for (int i = 0; i < folders.size(); i++) {
      Path folder = folders.get(i);
      Path file = Files.createDirectories(folder.resolve("한글 source")).resolve("same.txt");
      Files.writeString(file, "origin " + i + "\n" + TOKEN + " active\n");
      names.add(file);
      Path excluded = Files.createDirectories(folder.resolve(i == 0 ? "custom-ignore" : "node_modules")).resolve("ignored.txt");
      Files.writeString(excluded, TOKEN);
    }
    Files.writeString(folders.getFirst().resolve(".gitignore"), "custom-ignore/\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    Path large = Files.createDirectories(folders.get(1).resolve("large"));
    for (int i = 0; i < 1000; i++) Files.writeString(large.resolve("module-" + i + ".txt"), "fixture file " + i);
    sample(fixture, "before");
    for (int i = 0; i < folders.size(); i++) {
      var w = windows.get(folders.get(i));
      long start = System.nanoTime();
      Object popup = open(w, false);
      type(popup, TOKEN);
      var table = (JTable)field(popup, "results");
      var nativePanel = (Container)field(popup, "panel");
      var expected = names.get(i);
      await("Wrong folder or exclusions for " + expected, () -> table.getRowCount() == 1 &&
        ((FindPopupItem)table.getValueAt(0, 0)).getUsage().getMergedInfos()[0].getVirtualFile().toNioPath().equals(expected));
      Files.writeString(fixture.resolve("native-search-times.txt"), i + " first result ms " + (System.nanoTime()-start)/1_000_000 + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
      int index = i;
      await("Missing native code preview", () -> Arrays.stream(EditorFactory.getInstance().getAllEditors()).anyMatch(ed ->
        SwingUtilities.isDescendingFrom(ed.getComponent(), nativePanel) && ed.getComponent().isShowing() &&
        ed.getDocument().getText().contains("origin " + index)));
      if (i == 0) sample(fixture, "preview");
      if (i == 0) ui(() -> {
        key((Component)field(popup, "query"), KeyEvent.VK_ENTER, KeyEvent.CTRL_DOWN_MASK);
        if (!nativePanel.isShowing()) throw new AssertionError("Unavailable Find tool window shortcut dismissed the results");
        return null;
      });
      type(popup, "absent-immediate");
      await("Previous search did not cancel", () -> table.getRowCount() == 0);
      type(popup, TOKEN);
      await("New query did not finish", () -> table.getRowCount() == 1);
      ui(() -> {
        table.setRowSelectionInterval(0, 0);
        if (index == 1) {
          Rectangle cell = table.getCellRect(0,0,true);
          IdeEventQueue.getInstance().dispatchEvent(new MouseEvent(table, MouseEvent.MOUSE_PRESSED, System.currentTimeMillis(),
            0, cell.x + 5, cell.y + 5, 2, false, MouseEvent.BUTTON1));
        } else key((Component)field(popup, "query"), KeyEvent.VK_ENTER, 0);
        return null;
      });
      await("Wrong destination tab or editor position", () -> expected.equals(((VirtualFile)call(w, "selectedFile")).toNioPath()) &&
        ((Editor)call(w, "editor")).getCaretModel().getLogicalPosition().line == 1);
    }
    checkIgnoredReplace(first, folders.getFirst());
    checkOutsideClicks(first, second);
    checkSelectedReplace(windows.get(folders.get(2)), folders.get(2));
    checkKeymap(first);
    Path edited = names.get(1), bulk = large.resolve("bulk.txt");
    Files.writeString(bulk, (TOKEN + "\n").repeat(175));
    String dirty = "unsaved prefix\n" + TOKEN + " active\n";
    ui(() -> { WriteCommandAction.runWriteCommandAction(project, () -> document(edited).setText(dirty)); return null; });
    var popup = open(second, true);
    type(popup, TOKEN);
    var panel = field(popup, "panel");
    ui(() -> { ((JTextArea)field(panel, "myReplaceComponent")).setText(REPLACEMENT); return null; });
    var button = (JButton)field(panel, "myReplaceAllButton");
    await("Native Replace All not enabled", () -> button.isShowing() && button.isEnabled());
    ui(() -> { SwingUtilities.invokeLater(button::doClick); return null; });
    // IDEA asks for confirmation when the preview spans multiple files.
    await("Replace All did not complete", () -> {
      for (Window w : Window.getWindows()) {
        if (w instanceof JDialog d && d.isShowing() && d.getTitle().equals(com.intellij.find.FindBundle.message("find.replace.all.confirmation.title"))) {
          if (!((DialogWrapper)popup).isShowing()) throw new AssertionError("Replace All confirmation dismissed its search window");
          JButton yes = button(d.getContentPane(), com.intellij.find.FindBundle.message("find.replace.command"));
          if (yes != null && yes.isEnabled()) SwingUtilities.invokeLater(yes::doClick);
        }
      }
      return document(edited).getText().equals(dirty.replace(TOKEN, REPLACEMENT));
    }, true);
    if (!Files.readString(bulk).equals((REPLACEMENT + "\n").repeat(175)) ||
        !Files.readString(edited).contains("origin 1") || !ui(() -> FileDocumentManager.getInstance().isDocumentUnsaved(document(edited))))
      throw new AssertionError("Bulk replacement truncated, or unsaved document unexpectedly saved");
    for (int i = 0; i < folders.size(); i++) {
      if (i != 1 && !Files.readString(names.get(i)).contains(TOKEN) ||
          !Files.readString(folders.get(i).resolve(i == 0 ? "custom-ignore" : "node_modules").resolve("ignored.txt")).equals(TOKEN))
        throw new AssertionError("Replacement escaped folder scope");
    }
    history(second, false);
    await("Ctrl+Z did not undo the full batch", () -> document(edited).getText().equals(dirty) && document(bulk).getText().equals((TOKEN+"\n").repeat(175)));
    if (!Files.readString(bulk).equals((TOKEN + "\n").repeat(175))) throw new AssertionError("Undo of unopened file was not saved to disk");
    history(second, true);
    await("Redo did not restore the unopened file", () -> Files.readString(bulk).equals((REPLACEMENT+"\n").repeat(175)) &&
      document(edited).getText().equals(dirty.replace(TOKEN, REPLACEMENT)));
    history(second, false);
    await("Second undo changed the saved state", () -> Files.readString(bulk).equals((TOKEN+"\n").repeat(175)) &&
      document(edited).getText().equals(dirty) && Files.readString(edited).contains("origin 1"));
    sample(fixture, "closed");
    ui(() -> {
      if (ProjectManager.getInstance().getOpenProjects().length != 0 || ProjectRootManager.getInstance(project).getContentRoots().length != 0)
        throw new AssertionError("Native search imported a project");
      FileDocumentManager.getInstance().saveDocument(document(edited));
      call(second, "open", new Class<?>[]{Path.class,int.class,int.class}, saved, 0, 0);
      return null;
    });
    checkRegularProject(fixture, windows);
  }

  private static void click(Component target, Point point) {
    for (int id : new int[]{MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED}) {
      int modifiers = id == MouseEvent.MOUSE_PRESSED ? InputEvent.BUTTON1_DOWN_MASK : 0;
      IdeEventQueue.getInstance().dispatchEvent(new MouseEvent(target, id, System.currentTimeMillis(), modifiers,
        point.x, point.y, 1, false, MouseEvent.BUTTON1));
    }
  }

  private static void checkOutsideClicks(Object first, Object second) throws Exception {
    boolean originalPin = ui(() -> UISettings.getInstance().getPinFindInPath());
    try {
      JTree tree = ui(() -> {
        UISettings.getInstance().setPinFindInPath(false);
        var sidebar = (JTabbedPane)field(first, "sidebar");
        sidebar.setSelectedIndex(0);
        return (JTree)field(field(first, "side"), "tree");
      });
      await("Missing fixture folder tree", () -> tree.isShowing() && tree.getRowCount() > 0);
      for (Object from : List.of(first, second)) {
        boolean replace = from == second;
        var popup = (DialogWrapper)open(from, replace);
        ui(() -> {
          var query = (JTextArea)field(popup, "query");
          click(query, new Point(3, 3));
          if (!popup.isShowing()) throw new AssertionError("Search closed on an inside click");
          tree.clearSelection();
          Rectangle row = tree.getRowBounds(0);
          click(tree, new Point(row.x + row.width / 2, row.y + row.height / 2));
          if (!tree.isRowSelected(0)) throw new AssertionError("First outside click did not select the tree row");
          return null;
        });
        await("Search stayed open after clicking " + (replace ? "another folder" : "its own folder"), popup::isDisposed);
      }
      var editorPopup = (DialogWrapper)open(second, false);
      ui(() -> {
        var editor = (Editor)call(second, "editor");
        var point = editor.logicalPositionToXY(new com.intellij.openapi.editor.LogicalPosition(0, 2));
        point.y += editor.getLineHeight() / 2;
        click(editor.getContentComponent(), point);
        return null;
      });
      await("Editor click did not dismiss search and move the caret", () -> editorPopup.isDisposed() &&
        ((Editor)call(second, "editor")).getCaretModel().getLogicalPosition().line == 0);
      var focusPopup = (DialogWrapper)open(first, false);
      await("Search did not gain focus before switching frames", focusPopup.getWindow()::isFocused);
      ui(() -> { call(second, "activate"); return null; });
      await("Auxiliary frame did not gain focus", ((JFrame)field(second, "frame"))::isFocused);
      var otherEditor = ui(() -> ((Editor)call(second, "editor")).getContentComponent());
      ui(otherEditor::requestFocusInWindow);
      await("Switching to an auxiliary frame did not dismiss search", focusPopup::isDisposed);
      await("Closing search took focus from the other editor", otherEditor::isFocusOwner);
      ui(() -> { UISettings.getInstance().setPinFindInPath(true); return null; });
      var pinned = (DialogWrapper)open(second, false);
      ui(() -> {
        var editor = (Editor)call(first, "editor");
        click(editor.getContentComponent(), new Point(8, 8));
        call(first, "activate");
        return null;
      });
      await("Could not return to the fixture editor", ((JFrame)field(first, "frame"))::isActive);
      ui(() -> {
        if (!pinned.isShowing()) throw new AssertionError("Pinned search closed on an outside click");
        pinned.getWindow().toFront();
        pinned.getPreferredFocusedComponent().requestFocusInWindow();
        return null;
      });
      await("Pinned search did not regain focus", pinned.getWindow()::isFocused);
      ui(() -> {
        key((Component)field(pinned, "query"), KeyEvent.VK_ESCAPE, 0);
        return null;
      });
      await("Escape did not close the pinned search", pinned::isDisposed);
    } finally { ui(() -> { UISettings.getInstance().setPinFindInPath(originalPin); return null; }); }
  }

  private static void checkRegularProject(Path fixture, Map<Path,Object> windows) throws Exception {
    Path root = fixture.resolve("regular project");
    Path config = Files.createDirectories(root.resolve(".idea"));
    Files.writeString(config.resolve("misc.xml"), "<project version=\"4\"/>");
    com.intellij.ide.trustedProjects.TrustedProjects.setProjectTrusted(root, true);
    var manager = ProjectManagerEx.getInstanceEx();
    Project regular = manager.openProject(root, OpenProjectTask.build().withForceOpenInNewFrame(true));
    if (regular == null) throw new AssertionError("Could not open the regular fixture project");
    try {
      await("Regular project and LightEdit did not coexist", () -> regular.isOpen() &&
        windows.size() == 3 && com.intellij.openapi.wm.WindowManager.getInstance().getFrame(regular).isShowing());
      ui(() -> {
        var actions = ActionManager.getInstance();
        for (String id : List.of("LightFolder.FindInFolder", "LightFolder.ReplaceInFolder")) {
          var action = actions.getAction(id);
          var event = AnActionEvent.createEvent(action, SimpleDataContext.getProjectContext(regular),
            action.getTemplatePresentation().clone(), ActionPlaces.MAIN_MENU, ActionUiKind.NONE, null);
          action.update(event);
          if (event.getPresentation().isEnabledAndVisible()) throw new AssertionError("Folder action active in regular project: " + id);
        }
        return null;
      });
      var finder = FindManager.getInstance(regular);
      for (boolean replace : List.of(false, true)) {
        ui(() -> {
          var model = new FindModel();
          model.setMultipleFiles(true);
          model.setReplaceState(replace);
          finder.showFindDialog(model, () -> {});
          return null;
        });
        await("Regular IDEA search lost its original scopes or buttons", () -> {
          Object helper = field(finder, "myHelper");
          if (helper == null) return false;
          var popup = (FindPopupPanel)field(helper, "myUI");
          var scope = (FindPopupScopeUI)field(popup, "myScopeUI");
          return popup.isShowing() && ((JButton)field(popup, "myOKButton")).isShowing() &&
            ((JButton)field(popup, "myReplaceAllButton")).isShowing() == replace &&
            Arrays.stream(scope.getComponents()).map(pair -> pair.first.name).toList().equals(List.of("Project", "Module", "Directory", "Scope"));
        });
        ui(() -> { finder.closeFindDialog(); return null; });
      }
    } finally {
      ui(() -> { manager.closeAndDispose(regular); return null; });
    }
  }

  private static void checkKeymap(Object window) throws Exception {
    var manager = com.intellij.openapi.keymap.ex.KeymapManagerEx.getInstanceEx();
    var previous = ui(manager::getActiveKeymap);
    int mods = KeyEvent.CTRL_DOWN_MASK | KeyEvent.ALT_DOWN_MASK;
    try {
      ui(() -> {
        var custom = previous.deriveKeymap("Fixture folder find");
        custom.removeAllActionShortcuts("FindInPath");
        custom.addShortcut("FindInPath", new com.intellij.openapi.actionSystem.KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_F7, mods), null));
        manager.setActiveKeymap(custom);
        return null;
      });
      var popup = open(window, KeyEvent.VK_F7, mods);
      ui(() -> { key((Component)field(popup, "query"), KeyEvent.VK_ESCAPE, 0); return null; });
    } finally { ui(() -> { manager.setActiveKeymap(previous); return null; }); }
  }

  private static void history(Object window, boolean redo) throws Exception {
    var target = ui(() -> {
      call(window,"activate");
      var component = ((Editor)call(window,"editor")).getContentComponent();
      component.requestFocusInWindow();
      return component;
    });
    await("Origin editor did not regain keyboard focus", target::isFocusOwner);
    ui(() -> { key(target, KeyEvent.VK_Z, redo ? SEARCH_MODS : KeyEvent.CTRL_DOWN_MASK); return null; });
  }

  private static void checkSelectedReplace(Object window, Path folder) throws Exception {
    String original = "CODE_42 code_42\nCODE_57 preCODE_88\n";
    Path text = folder.resolve("selected.txt");
    Path markdown = folder.resolve("selected.md");
    Files.writeString(text, original);
    Files.writeString(markdown, original);
    Object popup = open(window, false);
    var panel = (com.intellij.find.impl.FindPopupPanel)field(popup, "panel");
    var table = (JTable)field(popup, "results");
    ui(() -> {
      key((Component)field(popup, "query"), KeyEvent.VK_R, SEARCH_MODS);
      var model = panel.getHelper().getModel();
      if (!model.isReplaceState()) throw new AssertionError("Ctrl+Shift+R did not switch the open popup");
      model.setRegularExpressions(true);
      model.setWholeWordsOnly(true);
      model.setCaseSensitive(true);
      panel.initByModel();
      Object header = field(panel, "header");
      var mask = (JCheckBox)field(header, "cbFileFilter");
      if (!mask.isSelected()) mask.doClick();
      ((JComboBox<?>)field(header,"fileMaskField")).setSelectedItem("*.txt");
      ((JTextArea)field(popup, "query")).setText("CODE_(\\d+)");
      ((JTextArea)field(panel, "myReplaceComponent")).setText("earlier draft");
      return null;
    });
    await("Expected two filtered regex matches", () -> table.getRowCount() == 2 && panel.getHelper().getModel().isRegularExpressions());
    ui(() -> {
      table.setRowSelectionInterval(0,0);
      ((JTextArea)field(panel, "myReplaceComponent")).setText("NUMBER_$1");
      ((JButton)field(popup,"replaceSelected")).doClick(0);
      return null;
    });
    await("Selected replacement did not expand the capture group", () -> Files.readString(text).equals(original.replaceFirst("CODE_42","NUMBER_42")));
    if (!Files.readString(markdown).equals(original)) throw new AssertionError("Replace Selected ignored the file mask");
    ui(() -> {
      var model = panel.getHelper().getModel();
      model.setRegularExpressions(false); model.setWholeWordsOnly(false); model.setCaseSensitive(false);
      model.setFileFilter(null); panel.initByModel();
      key((Component)field(popup, "query"), KeyEvent.VK_ESCAPE, 0);
      return null;
    });
    await("Escape did not close the originating popup", () -> !panel.isShowing());
  }

  private static void sample(Path fixture, String phase) throws Exception {
    Files.writeString(fixture.resolve("search-sample-" + phase), "");
    for (int i = 0; i < 50 && !Files.exists(fixture.resolve("search-ack-" + phase)); i++) Thread.sleep(100);
  }

  private static JButton button(Container parent, String label) {
    for (Component child : parent.getComponents()) {
      if (child instanceof JButton button && label.equals(button.getText())) return button;
      if (child instanceof Container c) { var found = button(c, label); if (found != null) return found; }
    }
    return null;
  }
}
