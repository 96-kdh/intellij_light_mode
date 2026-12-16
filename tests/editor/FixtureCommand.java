package lighteditfixture;

import com.intellij.ide.CliResult;
import com.intellij.ide.actions.ShowSettingsUtilImpl;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.actionSystem.ex.ActionManagerEx;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ApplicationStarter;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.vfs.VirtualFile;
import kotlin.coroutines.Continuation;
import javax.swing.*;
import javax.swing.tree.*;
import java.awt.Component;
import java.awt.image.BufferedImage;
import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** Test-only command in a separate plugin. It only accepts its own temporary IDE profile. */
public final class FixtureCommand implements ApplicationStarter {
  public String getCommandName() { return "lightedit-release-smoke"; }
  public boolean isHeadless() { return false; }
  public boolean canProcessExternalCommandLine() { return true; }
  public int getRequiredModality() { return NON_MODAL; }

  public Object processExternalCommandLine(List<String> args, String cwd, Continuation<? super CliResult> continuation) {
    Path fixture = Path.of(args.get(1)).toAbsolutePath().normalize();
    String phase = args.get(2);
    if (!Files.isRegularFile(fixture.resolve(".lightedit-test")) ||
        !Path.of(PathManager.getConfigPath()).toAbsolutePath().normalize().startsWith(fixture) ||
        !List.of("welcome", "first", "restore", "without-git").contains(phase)) return new CliResult(1, "Invalid fixture");
    var app = ApplicationManager.getApplication();
    app.executeOnPooledThread(() -> {
      boolean completed = false;
      try {
        exercise(fixture, phase);
        Files.writeString(fixture.resolve(phase + ".ok"), Long.toString(ProcessHandle.current().pid()));
        completed = true;
      } catch (Throwable failure) {
        var trace = new StringWriter();
        failure.printStackTrace(new PrintWriter(trace));
        try { Files.writeString(fixture.resolve(phase + ".error"), trace.toString()); } catch (IOException ignored) {}
      } finally {
        boolean failed = !completed;
        app.invokeLater(() -> app.exit(failed, true, false));
      }
    });
    return new CliResult(0, null);
  }

  static <T> T ui(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    ApplicationManager.getApplication().invokeLater(task);
    return task.get(30, TimeUnit.SECONDS);
  }

  static Object field(Object obj, String name) throws ReflectiveOperationException {
    var f = obj.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(obj);
  }

  static Object call(Object obj, String name, Class<?>[] types, Object... values) throws ReflectiveOperationException {
    var method = obj.getClass().getDeclaredMethod(name, types);
    method.setAccessible(true);
    return method.invoke(obj, values);
  }

  static Object call(Object obj, String name) throws ReflectiveOperationException {
    return call(obj, name, new Class<?>[0]);
  }

  static void await(String reason, Callable<Boolean> check) throws Exception {
    await(reason, check, false);
  }

  static void await(String reason, Callable<Boolean> check, boolean modal) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (System.nanoTime() < end) {
      if (modal) {
        var poll = new FutureTask<>(check);
        ApplicationManager.getApplication().invokeLater(poll, com.intellij.openapi.application.ModalityState.any());
        if (poll.get(10, TimeUnit.SECONDS)) return;
      } else if (ui(check)) return;
      Thread.sleep(200);
    }
    throw new AssertionError(reason);
  }

  @SuppressWarnings("unchecked")
  static Map<Path, Object> windows() throws Exception {
    Class<?> service = Class.forName("org.lighteditfolder.FolderWindows", true, FixtureCommand.class.getClassLoader());
    return (Map<Path, Object>)field(ApplicationManager.getApplication().getService(service), "windows");
  }

  private static void exercise(Path root, String phase) throws Exception {
    List<Path> folders = Files.readAllLines(root.resolve("folders.txt")).stream().map(Path::of).toList();
    if (phase.equals("welcome")) { WelcomeChecks.run(folders); return; }
    await("Expected independent folders in this JVM", () -> windows().keySet().equals(new HashSet<>(folders)) &&
        windows().values().stream().allMatch(w -> {
          try { return ((JFrame)field(w, "frame")).isShowing(); } catch (Exception e) { throw new RuntimeException(e); }
        }));
    var first = ui(() -> windows().get(folders.get(0)));
    var second = ui(() -> windows().get(folders.get(1)));
    ui(() -> {
      checkWindowChrome();
      for (var window : windows().values()) {
        var frame = (JFrame)field(window, "frame");
        var images = frame.getIconImages();
        var image = images.stream().filter(i -> i.getWidth(null) == 256).findFirst();
        if (image.isEmpty()) throw new AssertionError(frame.getTitle() + " has icon widths " +
          images.stream().map(i -> i.getWidth(null)).toList());
        var bitmap = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
        var gfx = bitmap.createGraphics();
        try { gfx.drawImage(image.get(), 0, 0, null); } finally { gfx.dispose(); }
        if (bitmap.getRGB(150,174) != 0xff6ce5c3 || bitmap.getRGB(181,184) != 0xff0e3531)
          throw new AssertionError(String.format("%s has incorrect badge colors %08x, %08x",
            frame.getTitle(), bitmap.getRGB(150,174), bitmap.getRGB(181,184)));
      }
      return null;
    });
    Path saved = folders.get(1).resolve("saved.txt");
    if (phase.equals("first")) {
      ui(() -> {
        call(second, "open", new Class<?>[]{Path.class, int.class, int.class}, saved, 0, 0);
        var file = (VirtualFile)call(second, "selectedFile");
        var docs = FileDocumentManager.getInstance();
        var doc = docs.getDocument(file);
        if (doc == null) throw new AssertionError("File has no document");
        WriteAction.run(() -> doc.setText("saved in the fixture\n"));
        if (!docs.isDocumentUnsaved(doc)) throw new AssertionError("Document was not dirty");
        call(second, "saveSelected");
        return null;
      });
      if (!Files.readAllLines(saved).equals(List.of("saved in the fixture"))) throw new AssertionError("Save did not write the document");
      ui(() -> { call(first, "showChanges"); return null; });
      for (var group : List.of("STAGED", "UNSTAGED")) {
        await("Missing change row " + group, () -> {
          var tree = (JTree)field(field(first, "changes"), "tree");
          var rootNode = (DefaultMutableTreeNode)tree.getModel().getRoot();
          for (var children = rootNode.children(); children.hasMoreElements();) {
            var node = (DefaultMutableTreeNode)children.nextElement();
            if (node.getUserObject().toString().equals(group) && node.getChildCount() == 1) {
              tree.setSelectionPath(new TreePath(((DefaultMutableTreeNode)node.getChildAt(0)).getPath()));
              return true;
            }
          }
          return false;
        });
        var left = group.equals("STAGED") ? "committed value" : "staged value";
        var right = group.equals("STAGED") ? "staged value" : "working value";
        await("Incorrect diff contents for " + group, () -> {
          Component view = (Component)field(first, "previewComponent");
          if (view == null) return false;
          var texts = Arrays.stream(EditorFactory.getInstance().getAllEditors())
              .filter(editor -> SwingUtilities.isDescendingFrom(editor.getComponent(), view))
              .map(editor -> editor.getDocument().getText()).toList();
          return texts.stream().anyMatch(s -> s.contains(left)) && texts.stream().anyMatch(s -> s.contains(right));
        });
      }
    } else {
      ui(() -> {
        VirtualFile file = (VirtualFile)call(second, "selectedFile");
        if (file == null || !file.toNioPath().equals(saved)) throw new AssertionError("Selected tab did not restore");
        if (phase.equals("without-git") && call(field(first, "git"), "backend") != null) throw new AssertionError("Expected Git-disabled editing");
        return null;
      });
    }
    if (phase.equals("first")) {
      FileTypeChecks.run(second, saved);
      WordCompletionChecks.run(second, saved);
      TreeContextChecks.run(root, second, saved);
      IgnoredTreeChecks.run(folders.getFirst(), first, second);
      NativeSearchChecks.run(root, folders, ui(FixtureCommand::windows), saved);
      checkSettingsMenu(second);
    }
    if (!phase.equals("without-git")) checkSettings(first, saved.getParent(), phase.equals("first"));
    else TreeContextChecks.closeWindows(root, ui(FixtureCommand::windows));
    if (phase.equals("restore")) IgnoredTreeChecks.restored(first, second);
  }

  static void checkWindowChrome() throws Exception {
    for (var w : java.awt.Window.getWindows()) {
      if (w.isShowing() && w instanceof com.intellij.openapi.wm.IdeFrame ide
          && com.intellij.ide.lightEdit.LightEdit.owns(ide.getProject()))
        throw new AssertionError("Visible platform LightEdit frame beside folder editors");
    }
    var bars = new ArrayList<JButton>();
    Class<?> frameClass = null;
    boolean customHeader = com.intellij.openapi.wm.impl.IdeFrameDecorator.Companion.isCustomDecorationActive();
    for (var window : windows().values()) {
      var frame = (JFrame)field(window, "frame");
      if (frameClass == null) frameClass = frame.getClass();
      if (frame.getClass() != frameClass || frame.getContentPane() != field(window, "panel"))
        throw new AssertionError("Editors use different frames");
      var menu = editorMenu(frame);
      if (menu == null || !menu.isShowing() || menu.getMenuCount() != 5 ||
          !List.of("File", "Edit", "View", "Git", "IDE Menus").equals(
            java.util.stream.IntStream.range(0, menu.getMenuCount()).mapToObj(i -> menu.getMenu(i).getText()).toList()))
        throw new AssertionError("Missing shared editor menu");
      if (customHeader && Arrays.stream(frame.getLayeredPane().getComponents()).noneMatch(c ->
          c.getClass().getSimpleName().equals("DefaultFrameHeader") && c.isShowing()
            && c.getHeight() > 0 && c.getY() + c.getHeight() <= menu.getY()))
        throw new AssertionError("Missing themed title bar above the menu");
      if (menu.getY() + menu.getHeight() > frame.getContentPane().getY())
        throw new AssertionError("Editor menu overlaps the editor");
      var status = (JLabel)field(window, "status");
      if (!status.isShowing() || !status.getText().startsWith("LightEdit mode"))
        throw new AssertionError("Missing editor status");
      // Built-in editor notification providers still query the platform's LightEdit file editor manager.
      if (call(window, "selectedEditor") instanceof FileEditor editor) {
        var project = (Project)field(window, "project");
        var manager = (com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl)
          com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project);
        manager.getTopComponents(editor);
      }
      var footer = ((java.awt.BorderLayout)frame.getContentPane().getLayout()).getLayoutComponent(java.awt.BorderLayout.SOUTH);
      var autosave = findAutosave(footer);
      if (autosave == null || !autosave.isShowing()) throw new AssertionError("Missing autosave control");
      bars.add(autosave);
    }
    if (bars.size() < 2) throw new AssertionError("Expected multiple editor windows");
    var first = bars.getFirst();
    String before = first.getText();
    first.doClick();
    try {
      if (before.equals(first.getText()) || bars.stream().anyMatch(button -> !first.getText().equals(button.getText())))
        throw new AssertionError("Autosave did not update across all editors");
    } finally { first.doClick(); }
  }

  static JMenuBar editorMenu(JFrame frame) {
    return Arrays.stream(frame.getLayeredPane().getComponents()).filter(JMenuBar.class::isInstance)
      .map(JMenuBar.class::cast).findFirst().orElseThrow();
  }

  private static JButton findAutosave(Component component) {
    if (component instanceof JButton b && b.getText().startsWith("Autosave: ")) return b;
    if (component instanceof java.awt.Container parent) for (var child : parent.getComponents()) {
      var button = findAutosave(child);
      if (button != null) return button;
    }
    return null;
  }

  private static JCheckBox findTreeOption(Component component) {
    if (component instanceof JCheckBox box && "폴더 트리 (Alt+1)".equals(box.getText()) && box.isShowing()) return box;
    if (component instanceof java.awt.Container parent) {
      for (var child : parent.getComponents()) {
        var match = findTreeOption(child);
        if (match != null) return match;
      }
    }
    return null;
  }

  private static void checkSettingsMenu(Object second) throws Exception {
    ui(() -> {
      var file = editorMenu((JFrame)field(second, "frame")).getMenu(0);
      for (int i = 0; i < file.getItemCount(); i++) {
        var item = file.getItem(i);
        if (item != null && item.getText().equals("LightEdit Folder Settings…")) {
          SwingUtilities.invokeLater(item::doClick);
          return null;
        }
      }
      throw new AssertionError("Missing File menu shortcut to Settings");
    });
    await("File menu did not open the dedicated Settings page", () -> {
      for (var window : java.awt.Window.getWindows()) {
        if (!window.isShowing()) continue;
        var box = findTreeOption(window);
        if (box == null) continue;
        var settings = com.intellij.openapi.options.ex.Settings.KEY.getData(com.intellij.ide.DataManager.getInstance().getDataContext(box));
        if (settings == null || settings.find("preferences.pluginManager") == null || settings.find("preferences.keymap") == null)
          throw new AssertionError("Missing native plugin or keymap page in this dialog");
        var dialog = com.intellij.openapi.ui.DialogWrapper.findInstance(box);
        ApplicationManager.getApplication().invokeLater(() -> dialog.close(com.intellij.openapi.ui.DialogWrapper.CANCEL_EXIT_CODE),
          com.intellij.openapi.application.ModalityState.stateForComponent(box));
        return true;
      }
      return false;
    }, true);
  }

  private static int row(JTable table, String id) {
    for (int i = 0; i < table.getRowCount(); i++) if (id.equals(table.getValueAt(i, 3))) return i;
    throw new AssertionError("Missing settings row " + id + " among " + table.getRowCount());
  }

  private static boolean actionRuns(Project project, String id) {
    var action = ActionManager.getInstance().getAction(id);
    var context = SimpleDataContext.getProjectContext(project);
    var event = AnActionEvent.createEvent(action, context, action.getTemplatePresentation().clone(), ActionPlaces.MAIN_MENU, ActionUiKind.NONE, null);
    var invoked = new java.util.concurrent.atomic.AtomicBoolean();
    ((ActionManagerEx)ActionManager.getInstance()).performWithActionCallbacks(action, event, () -> invoked.set(true));
    return invoked.get();
  }

  private static void checkSettings(Object first, Path root, boolean initial) throws Exception {
    Project project = (Project)field(first, "project");
    Configurable cfg = ui(() -> {
      boolean registered = ShowSettingsUtilImpl.getConfigurables(project, true, true).stream()
        .anyMatch(c -> c instanceof SearchableConfigurable s && "org.lighteditfolder.settings".equals(s.getId()));
      if (!registered) throw new AssertionError("Missing native Settings registration");
      var settings = (Configurable)Class.forName("org.lighteditfolder.FolderConfigurable").getConstructor().newInstance();
      settings.createComponent();
      call(field(settings, "inventory"), "load");
      return settings;
    });
    try {
      var inventory = field(cfg, "inventory");
      await("Settings inventory did not load", () -> (boolean)field(inventory, "ready"));
      ui(() -> {
        var table = (JTable)field(inventory, "table");
        var filter = (JComboBox<?>)field(inventory, "filter");
        var kind = (JComboBox<?>)field(inventory, "kind");
        if (table.getRowCount() < 100) throw new AssertionError("Incomplete native action catalog");
        filter.setSelectedIndex(3);
        if (table.isCellEditable(row(table, "FindInPath"), 0)) throw new AssertionError("Project-only FindInPath was editable");
        filter.setSelectedIndex(0);
        int reload = row(table, "SynchronizeCurrentFile");
        if (!table.isCellEditable(reload, 0) || table.isCellEditable(reload, 1)) throw new AssertionError("Incorrect tree command settings");
        kind.setSelectedIndex(1);
        row(table, "Git4Idea");
        kind.setSelectedIndex(3);
        row(table, "org.lighteditfolder.settings");
        kind.setSelectedIndex(0);
        int duplicate = row(table, "EditorDuplicate");
        int toggleCase = row(table, "EditorToggleCase");
        if (!table.isCellEditable(duplicate, 0) || (boolean)table.getValueAt(duplicate, 0) != initial ||
            (boolean)table.getValueAt(toggleCase, 1) == initial || cfg.isModified()) throw new AssertionError("Incorrect stored native preferences");
        var search = (JComboBox<?>)field(cfg, "search");
        var files = (JComboBox<?>)field(cfg, "files");
        var tree = (JCheckBox)field(cfg, "tree");
        var changes = (JCheckBox)field(cfg, "changes");
        var git = (JCheckBox)field(cfg, "git");
        var completion = (JCheckBox)field(cfg, "wordCompletion");
        var preset = (JComboBox<?>)field(cfg, "preset");
        var quickStart = (JCheckBox)field(cfg, "quickStart");
        if (quickStart.isSelected() == initial) throw new AssertionError("Wrong launcher preference");
        if (search.getSelectedIndex() != (initial ? 0 : 2) || files.getSelectedIndex() != (initial ? 0 : 2) ||
            tree.isSelected() != initial || changes.isSelected() != initial || git.isSelected() != initial || completion.isSelected() != initial ||
            !preset.isEnabled() || !Objects.toString(preset.getSelectedItem()).equals(initial ? "Light" : "Standard"))
          throw new AssertionError("Folder preferences did not restore");
        table.setValueAt(!initial, duplicate, 0);
        if (!cfg.isModified() || actionRuns(project, "EditorDuplicate") != initial) throw new AssertionError("Unapplied preferences leaked");
        cfg.reset();
        if (cfg.isModified() || (boolean)table.getValueAt(duplicate, 0) != initial) throw new AssertionError("Reset failed");
        table.setValueAt(!initial, duplicate, 0);
        table.setValueAt(initial, toggleCase, 1);
        search.setSelectedIndex(initial ? 2 : 0); files.setSelectedIndex(initial ? 2 : 0);
        tree.setSelected(!initial); changes.setSelected(!initial); git.setSelected(!initial);
        completion.setSelected(!initial);
        preset.setSelectedIndex(initial ? 1 : 0);
        quickStart.setSelected(initial);
        cfg.apply();
        if (cfg.isModified() || actionRuns(project, "EditorDuplicate") == initial ||
            !actionRuns(ProjectManager.getInstance().getDefaultProject(), "EditorDuplicate")) throw new AssertionError("Action policy not scoped to LightEdit");
        for (var window : windows().values()) {
          var sidebar = (JTabbedPane)field(window, "sidebar");
          if (sidebar.getTabCount() != (initial ? 0 : 2)) throw new AssertionError("Open window did not adopt feature changes");
        }
        return null;
      });
      if (initial) {
        ui(() -> { ((JButton)field(inventory, "reload")).doClick(); return null; });
        await("Catalog refresh lost the applied choices", () -> {
          if (!(boolean)field(inventory, "ready")) return false;
          var table = (JTable)field(inventory, "table");
          return Boolean.FALSE.equals(table.getValueAt(row(table, "EditorDuplicate"), 0)) &&
            Boolean.TRUE.equals(table.getValueAt(row(table, "EditorToggleCase"), 1));
        });
        checkFolderSearch(project, first, root);
      }
    } finally { ui(() -> { cfg.disposeUIResources(); return null; }); }
  }

  private static void checkFolderSearch(Project project, Object first, Path root) throws Exception {
    Object query = ui(() -> {
      var type = Class.forName("org.lighteditfolder.FolderSearchOptions");
      var ctor = type.getDeclaredConstructor(Project.class, Component.class, Path.class, String.class);
      ctor.setAccessible(true);
      var dialog = ctor.newInstance(project, field(first, "panel"), root, "S.VED");
      try {
        ((JCheckBox)field(dialog, "regex")).setSelected(true);
        ((JTextField)field(dialog, "mask")).setText("*.txt");
        return call(dialog, "selection");
      } finally { ((com.intellij.openapi.ui.DialogWrapper)dialog).close(1); }
    });
    var method = Class.forName("org.lighteditfolder.FindInFolderAction").getDeclaredMethod("search", Project.class, Path.class, List.class, String.class, query.getClass());
    method.setAccessible(true);
    var hits = (List<?>)method.invoke(null, project, root, List.of("README.md", "saved.txt"), "S.VED", query);
    if (hits.size() != 1 || !call(hits.getFirst(), "rel").equals("saved.txt") ||
        !call(hits.getFirst(), "line").equals(0) || !call(hits.getFirst(), "column").equals(0)) throw new AssertionError("Regex and mask search " + hits);
  }
}
