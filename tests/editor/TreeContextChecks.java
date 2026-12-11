package lighteditfixture;

import com.intellij.ide.IdeEventQueue;
import com.intellij.ide.DataManager;
import com.intellij.ide.ClipboardSynchronizer;
import com.intellij.ide.dnd.FileCopyPasteUtil;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.PlatformDataKeys;
import com.intellij.openapi.actionSystem.impl.ActionMenuItem;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;

import javax.swing.*;
import javax.swing.tree.*;
import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static lighteditfixture.FixtureCommand.*;

final class TreeContextChecks {
  private static final Class<?>[] OPEN = {Path.class, int.class, int.class};

  static void run(Path fixture, Object window, Path saved) throws Exception {
    Path root = saved.getParent(), dir = Files.createDirectory(root.resolve("menu fixtures"));
    Path left = Files.writeString(dir.resolve("left.txt"), "tree-left-before");
    Path right = Files.writeString(dir.resolve("right.txt"), "tree-right");
    Path unopened = Files.writeString(dir.resolve("unopened.txt"), "menu should not load this document");
    var side = field(window, "side");
    var tree = (JTree)field(side, "tree");
    ui(() -> {
      call(window, "activate");
      call(window, "open", OPEN, left, -1, 0);
      call(window, "open", OPEN, saved, -1, 0);
      call(side, "load", new Class<?>[]{Path.class}, root);
      return null;
    });
    await("Fixture file absent from the tree", () -> nodes(side).containsKey("menu fixtures/unopened.txt"));
    var docs = FileDocumentManager.getInstance();
    VirtualFile cold = ui(() -> LocalFileSystem.getInstance().findFileByNioFile(unopened));
    var projects = ui(() -> Set.of(ProjectManager.getInstance().getOpenProjects()));
    if (cold == null || ui(() -> docs.getCachedDocument(cold)) != null) throw new AssertionError("Expected an unopened file");
    select(side, tree, "menu fixtures/unopened.txt");
    sample(fixture, "before");
    show(tree);
    requireMenu("Compare with Current Editor", "File Properties", "Copy");
    sample(fixture, "open");
    for (int i = 0; i < 5; i++) {
      dismiss();
      show(tree);
    }
    dismiss();
    sample(fixture, "closed");
    if (ui(() -> docs.getCachedDocument(cold)) != null || !projects.equals(ui(() -> Set.of(ProjectManager.getInstance().getOpenProjects()))))
      throw new AssertionError("Opening the popup loaded an editor document or opened a project");

    var current = ui(() -> docs.getDocument((VirtualFile)call(window, "selectedFile")));
    String original = ui(current::getText), originalDisk = Files.readString(saved);
    ui(() -> { WriteAction.run(() -> current.setText(original + "unsaved menu fixture")); return null; });
    Files.writeString(left, "tree-left-external-on-disk");
    select(side, tree, "menu fixtures/left.txt");
    show(tree);
    click("Reload from Disk");
    await("Reload did not update the selected document", () ->
      docs.getDocument(LocalFileSystem.getInstance().findFileByNioFile(left)).getText().equals("tree-left-external-on-disk"));
    select(side, tree, saved.getFileName().toString());
    ui(() -> { key(tree, KeyEvent.VK_F5); return null; });
    if (!ui(() -> docs.isDocumentUnsaved(current) && current.getText().equals(original + "unsaved menu fixture")) ||
        !Files.readString(saved).equals(originalDisk))
      throw new AssertionError("Reload lost or saved an unrelated edit or discarded an in-memory edit");
    ui(() -> { WriteAction.run(() -> current.setText(original)); call(window, "saveSelected"); return null; });

    select(side, tree, "menu fixtures");
    show(tree);
    await("No directory-scoped search", () -> item("Find in Files…") != null && item("Replace in Files…") != null && item("File Properties") == null);
    click("Find in Files…");
    var frame = (JFrame)field(window, "frame");
    await("Find did not use the selected directory", () -> {
      for (Window w : frame.getOwnedWindows()) {
        if (!(w instanceof JDialog d) || !d.isShowing()) continue;
        var search = DialogWrapper.findInstance(d.getContentPane());
        if (search == null || !search.getClass().getName().endsWith(".NativeFolderSearch")) continue;
        if (!dir.equals(field(field(search, "scope"), "root"))) throw new AssertionError("Wrong search root");
        search.close(DialogWrapper.CANCEL_EXIT_CODE);
        return true;
      }
      return false;
    });
    Path added = Files.writeString(dir.resolve("new from disk.txt"), "new file");
    select(side, tree, "menu fixtures");
    ui(() -> { key(tree, KeyEvent.VK_F5); return null; });
    await("Directory F5 did not refresh the tree", () -> nodes(side).containsKey("menu fixtures/" + added.getFileName()));
    select(side, tree, "menu fixtures/left.txt", "menu fixtures/right.txt");
    show(tree);
    await("Wrong multi-selection actions", () -> item("Compare Files") != null && item("Compare with Current Editor") == null);
    click("Compare Files");
    var diffWindow = new AtomicReference<Window>();
    await("Diff did not display the two selected files", () -> {
      var editors = EditorFactory.getInstance().getAllEditors();
      for (Window w : Window.getWindows()) {
        if (!w.isShowing() || w == frame || w.getOwner() != frame) continue;
        var texts = Arrays.stream(editors).filter(e -> SwingUtilities.getWindowAncestor(e.getComponent()) == w)
          .map(e -> e.getDocument().getText()).toList();
        if (texts.contains("tree-left-external-on-disk") && texts.contains("tree-right")) {
          diffWindow.set(w);
          w.dispatchEvent(new WindowEvent(w, WindowEvent.WINDOW_CLOSING));
          return true;
        }
      }
      return false;
    });
    await("Diff dialog did not close", () -> !diffWindow.get().isShowing(), true);
    select(side, tree);
    show(tree);
    await("Blank space did not target the folder root", () -> item("Find in Files…") != null && item("Rename…") == null);
    dismiss();
    select(side, tree, "menu fixtures/right.txt");
    ui(() -> { key(tree, KeyEvent.VK_F10); return null; });
    await("Shift+F10 did not open the menu", () -> item("File Properties") != null);
    // A key-release or deferred focus change must not immediately close the popup.
    Thread.sleep(250);
    requireMenu("File Properties");
    chooseProperty("Make Read-only");
    await("File stayed writable", () -> !LocalFileSystem.getInstance().findFileByNioFile(right).isWritable());
    select(side, tree, "menu fixtures/right.txt");
    show(tree);
    chooseProperty("Make Writable");
    await("File stayed read-only", () -> LocalFileSystem.getInstance().findFileByNioFile(right).isWritable());
    Files.writeString(unopened, "line one\nline two\n");
    select(side, tree, "menu fixtures/unopened.txt");
    ui(() -> { key(tree, KeyEvent.VK_F5); return null; });
    await("Fixture bytes were not refreshed", () -> new String(cold.contentsToByteArray()).startsWith("line one"));
    show(tree);
    chooseProperty("ConvertToWindowsLineSeparators");
    await("The selected file was not converted", () -> Files.readString(unopened).equals("line one\r\nline two\r\n"));
    checkClipboard(fixture, dir, right, side, tree);
    checkFileOperations(dir, window, side, tree);
  }

  /** Full-row double click, Cut/Delete menu entries, VFS moves that keep tabs, permanent delete that closes tabs, numbered copies. */
  private static void checkFileOperations(Path dir, Object window, Object side, JTree tree) throws Exception {
    Path target = dir.resolve("unopened.txt");
    ui(() -> {
      var node = nodes(side).get("menu fixtures/unopened.txt");
      var path = new TreePath(node.getPath());
      tree.clearSelection();
      tree.scrollPathToVisible(path);
      var bounds = tree.getPathBounds(path);
      int x = bounds.x + bounds.width + 12, y = bounds.y + bounds.height / 2;
      if (x >= tree.getWidth()) throw new AssertionError("Tree too narrow to click outside the label");
      for (int count = 1; count <= 2; count++)
        for (int id : new int[]{MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED})
          tree.dispatchEvent(new MouseEvent(tree, id, System.currentTimeMillis(), id == MouseEvent.MOUSE_PRESSED ? InputEvent.BUTTON1_DOWN_MASK : 0,
            x, y, count, false, MouseEvent.BUTTON1));
      return null;
    });
    await("Double click beside the file name did not open it",
      () -> call(window, "selectedFile") instanceof VirtualFile f && target.equals(f.toNioPath()));

    select(side, tree, "menu fixtures/right.txt");
    show(tree);
    requireMenu("Cut", "Copy");
    if (ui(() -> item("Delete") == null && item("Delete…") == null)) throw new AssertionError("Missing Delete from the file menu");
    dismiss();
    select(side, tree);
    show(tree);
    if (ui(() -> item("Delete") != null || item("Delete…") != null || item("Cut") != null)) throw new AssertionError("The folder root offered Delete or Cut");
    dismiss();

    var project = field(window, "project");
    var loader = side.getClass().getClassLoader();
    var clipboard = loader.loadClass("org.lighteditfolder.TreeClipboard");
    var move = clipboard.getDeclaredMethod("moveInto", com.intellij.openapi.project.Project.class, List.class, Path.class, boolean.class);
    move.setAccessible(true);
    Path from = Files.createDirectory(dir.resolve("move source")), to = Files.createDirectory(dir.resolve("move target"));
    Path moving = Files.writeString(from.resolve("moved.txt"), "moved"), clash = Files.writeString(to.resolve("moved.txt"), "existing");
    ui(() -> { call(window, "open", OPEN, moving, -1, 0); return null; });
    ui(() -> { move.invoke(null, project, List.of(moving), to, true); return null; });
    Path numbered = to.resolve("moved (1).txt");
    await("Move lost the file or overwrote the existing one", () -> Files.readString(numbered).equals("moved") &&
      Files.readString(clash).equals("existing") && !Files.exists(moving));
    await("The open tab did not follow the moved file", () -> call(window, "selectedFile") instanceof VirtualFile f && numbered.equals(f.toNioPath()));
    await("The tree did not show the moved file", () -> nodes(side).containsKey("menu fixtures/move target/moved (1).txt") &&
      !nodes(side).containsKey("menu fixtures/move source/moved.txt"));
    ui(() -> {
      try { move.invoke(null, project, List.of(from), from.resolve("x"), false); throw new AssertionError("Moved into a missing folder"); }
      catch (InvocationTargetException expected) { if (!(expected.getCause() instanceof IOException)) throw expected; }
      try { move.invoke(null, project, List.of(dir), from, false); throw new AssertionError("Moved a folder into itself"); }
      catch (InvocationTargetException expected) { if (!(expected.getCause() instanceof IOException)) throw expected; }
      return null;
    });

    var copy = clipboard.getDeclaredMethod("copyInto", List.class, Path.class, boolean.class);
    copy.setAccessible(true);
    copy.invoke(null, List.of(clash), to, true);
    if (!Files.readString(to.resolve("moved (2).txt")).equals("existing")) throw new AssertionError("Copy into the same folder was not numbered");

    select(side, tree, "menu fixtures/move target/moved (1).txt");
    var deleter = ui(() -> {
      var ctx = DataManager.getInstance().getDataContext(tree);
      var provider = PlatformDataKeys.DELETE_ELEMENT_PROVIDER.getData(ctx);
      if (provider == null || !provider.canDeleteElement(ctx)) throw new AssertionError("No delete provider for a file");
      return provider;
    });
    ui(() -> { call(deleter, "deletePermanently"); return null; });
    await("Delete left the file or its tab", () -> !Files.exists(numbered) &&
      !((Map<?, ?>)field(window, "open")).keySet().stream().anyMatch(f -> numbered.equals(((VirtualFile)f).toNioPath())));
    select(side, tree);
    ui(() -> {
      var ctx = DataManager.getInstance().getDataContext(tree);
      var provider = PlatformDataKeys.DELETE_ELEMENT_PROVIDER.getData(ctx);
      if (provider != null && provider.canDeleteElement(ctx)) throw new AssertionError("The folder root can be deleted");
      return null;
    });
  }

  private static void chooseProperty(String nameOrId) throws Exception {
    JMenu submenu = ui(() -> (JMenu)item("File Properties"));
    ui(() -> {
      MenuSelectionManager.defaultManager().setSelectedPath(new MenuElement[]{(JPopupMenu)submenu.getParent(), submenu, submenu.getPopupMenu()});
      submenu.setPopupMenuVisible(true);
      return null;
    });
    await("File Properties lacks " + nameOrId, () -> {
      for (var c : submenu.getMenuComponents()) {
        if (!(c instanceof ActionMenuItem it) || !it.isEnabled()) continue;
        if (nameOrId.equals(it.getText()) || nameOrId.equals(ActionManager.getInstance().getId(it.getAnAction()))) {
          MenuSelectionManager.defaultManager().clearSelectedPath();
          it.doClick();
          return true;
        }
      }
      return false;
    });
  }

  private static void checkClipboard(Path fixture, Path dir, Path source, Object side, JTree tree) throws Exception {
    select(side, tree, "menu fixtures/right.txt");
    var provider = ui(() -> {
      var ctx = DataManager.getInstance().getDataContext(tree);
      var copy = PlatformDataKeys.COPY_PROVIDER.getData(ctx);
      var paste = PlatformDataKeys.PASTE_PROVIDER.getData(ctx);
      if (copy == null || copy != paste || !copy.isCopyEnabled(ctx) || !paste.isPastePossible(ctx)) throw new AssertionError("Wrong tree clipboard target");
      return copy;
    });
    // Exercise the normal keymap and native actions using IDEA's in-memory clipboard in this test process.
    var sync = ClipboardSynchronizer.getInstance();
    var handler = ClipboardSynchronizer.class.getDeclaredField("myClipboardHandler");
    handler.setAccessible(true);
    var ctor = Class.forName(ClipboardSynchronizer.class.getName() + "$HeadlessClipboardHandler").getDeclaredConstructor();
    ctor.setAccessible(true);
    var previous = handler.get(sync);
    var oldTransfer = ui(tree::getTransferHandler);
    Path keyTarget = Files.createDirectory(dir.resolve("clipboard destination"));
    try {
      ui(() -> {
        handler.set(sync, ctor.newInstance());
        tree.setTransferHandler(null);
        call(side, "load", new Class<?>[]{Path.class}, dir.getParent());
        return null;
      });
      await("Missing paste target", () -> nodes(side).containsKey("menu fixtures/clipboard destination"));
      select(side, tree, "menu fixtures/right.txt");
      ui(() -> { key(tree, KeyEvent.VK_C); return null; });
      await("Ctrl+C did not copy the selected file list", () -> {
        var data = sync.getContents();
        return data != null && List.of(source).equals(FileCopyPasteUtil.getFiles(data));
      });
      select(side, tree, "menu fixtures/clipboard destination");
      ui(() -> { key(tree, KeyEvent.VK_V); return null; });
      await("Ctrl+V did not paste into the selected folder", () -> Files.exists(keyTarget.resolve("right.txt")) &&
        Files.readString(keyTarget.resolve("right.txt")).equals("tree-right"));
      Path cutSource = dir.resolve("left.txt");
      select(side, tree, "menu fixtures/left.txt");
      ui(() -> { key(tree, KeyEvent.VK_X); return null; });
      await("Ctrl+X did not put the file on the clipboard", () -> {
        var data = sync.getContents();
        return data != null && List.of(cutSource).equals(FileCopyPasteUtil.getFiles(data));
      });
      select(side, tree, "menu fixtures/clipboard destination");
      ui(() -> { key(tree, KeyEvent.VK_V); return null; });
      await("Ctrl+X, Ctrl+V did not move the file", () -> !Files.exists(cutSource) &&
        Files.readString(keyTarget.resolve("left.txt")).equals("tree-left-external-on-disk") &&
        nodes(side).containsKey("menu fixtures/clipboard destination/left.txt"));
    } finally {
      ui(() -> { handler.set(sync, previous); tree.setTransferHandler(oldTransfer); return null; });
    }
    var copy = provider.getClass().getDeclaredMethod("copyInto", List.class, Path.class);
    copy.setAccessible(true);
    var destination = Files.createDirectory(dir.resolve("pasted"));
    var folder = Files.createDirectory(dir.resolve("nested"));
    var child = Files.writeString(folder.resolve("child.txt"), "nested contents");
    copy.invoke(null, List.of(source, folder, child), destination);
    if (!Files.readString(destination.resolve("right.txt")).equals("tree-right") ||
        !Files.readString(destination.resolve("nested/child.txt")).equals("nested contents") || Files.exists(destination.resolve("child.txt")))
      throw new AssertionError("File/folder clipboard copy lost its structure");
    Files.writeString(destination.resolve("right.txt"), "existing");
    Path linked = fixture.resolve("clipboard-link-source");
    for (Path candidate : List.of(source, dir, linked)) {
      try { copy.invoke(null, List.of(candidate), destination); throw new AssertionError("Unsafe paste accepted: " + candidate); }
      catch (InvocationTargetException expected) { if (!(expected.getCause() instanceof IOException)) throw expected; }
    }
    if (!Files.readString(destination.resolve("right.txt")).equals("existing")) throw new AssertionError("Existing file was overwritten");
    try (var children = Files.list(destination)) {
      if (children.count() != 2) throw new AssertionError("A partial or staging copy was left behind");
    }
    Files.delete(linked.resolve("junction"));
  }

  @SuppressWarnings("unchecked")
  static Map<String,DefaultMutableTreeNode> nodes(Object side) throws Exception {
    return (Map<String,DefaultMutableTreeNode>)field(side, "fileNodes");
  }

  static void select(Object side, JTree tree, String... paths) throws Exception {
    ui(() -> {
      tree.clearSelection();
      for (String name : paths) {
        var node = nodes(side).get(name);
        if (node == null) throw new AssertionError(name);
        var path = new TreePath(node.getPath());
        tree.scrollPathToVisible(path);
        tree.addSelectionPath(path);
      }
      return null;
    });
    await("Tree did not receive focus", () -> {
      // The editor can regain OS focus a few events after an owned dialog closes.
      if (tree.isFocusOwner()) return true;
      tree.requestFocusInWindow();
      return false;
    });
  }

  static void key(JTree tree, int code) {
    int mods = switch (code) {
      case KeyEvent.VK_F10 -> KeyEvent.SHIFT_DOWN_MASK;
      case KeyEvent.VK_C, KeyEvent.VK_V, KeyEvent.VK_X -> KeyEvent.CTRL_DOWN_MASK;
      default -> 0;
    };
    for (int id : new int[]{KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED})
      IdeEventQueue.getInstance().dispatchEvent(new KeyEvent(tree, id, System.currentTimeMillis(), mods, code, KeyEvent.CHAR_UNDEFINED));
  }

  private static void show(JTree tree) throws Exception {
    ui(() -> {
      var row = tree.getSelectionPath();
      var bounds = row == null ? null : tree.getPathBounds(row);
      int x = bounds == null ? 8 : bounds.x + 5, y = bounds == null ? tree.getHeight() - 2 : bounds.y + bounds.height / 2;
      tree.dispatchEvent(new MouseEvent(tree, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), 0, x, y, 1, true, MouseEvent.BUTTON3));
      return null;
    });
    await("Right click did not open the tree menu", () -> item("Reload from Disk") != null);
  }

  private static JMenuItem item(String text) {
    for (var element : MenuSelectionManager.defaultManager().getSelectedPath()) {
      if (element instanceof JPopupMenu menu && menu.isShowing())
        for (var child : menu.getComponents())
          if (child instanceof JMenuItem item && text.equals(item.getText().replace("...", "…")) && item.isEnabled()) return item;
    }
    return null;
  }

  private static void requireMenu(String... texts) throws Exception {
    ui(() -> {
      for (String text : texts) if (item(text) == null) {
        var labels = new java.util.ArrayList<String>();
        for (var el : MenuSelectionManager.defaultManager().getSelectedPath())
          if (el instanceof JPopupMenu menu) for (var c : menu.getComponents()) if (c instanceof JMenuItem i) labels.add(i.getText());
        throw new AssertionError("Missing " + text + " from " + labels);
      }
      return null;
    });
  }

  private static void dismiss() throws Exception {
    ui(() -> { MenuSelectionManager.defaultManager().clearSelectedPath(); return null; });
    await("Context menu did not close", () -> item("Reload from Disk") == null);
  }

  private static void click(String text) throws Exception {
    ui(() -> { var item = item(text); MenuSelectionManager.defaultManager().clearSelectedPath(); item.doClick(); return null; });
  }

  private static void sample(Path fixture, String stage) throws Exception {
    System.gc();
    long heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    Path ready = fixture.resolve("tree-sample-" + stage);
    Files.writeString(fixture.resolve("tree-heap.tmp"), Long.toString(heap));
    Files.move(fixture.resolve("tree-heap.tmp"), ready);
    for (int i = 0; i < 80; i++) {
      if (Files.exists(fixture.resolve("tree-ack-" + stage))) return;
      Thread.sleep(100);
    }
    throw new AssertionError("Memory sample was not acknowledged: " + stage);
  }

  static void closeWindows(Path fixture, Map<Path,Object> windows) throws Exception {
    var ordered = ui(() -> List.copyOf(windows.values()));
    var first = (JFrame)field(ordered.get(0), "frame");
    var closing = (JFrame)field(ordered.get(1), "frame");
    var survivor = (JFrame)field(ordered.get(2), "frame");
    var activations = new AtomicInteger();
    var outside = ui(() -> {
      var f = new JFrame("Fixture foreground window");
      f.setSize(250, 120);
      f.setLocationByPlatform(true);
      survivor.setExtendedState(survivor.getExtendedState() | Frame.ICONIFIED);
      first.setExtendedState(first.getExtendedState() | Frame.ICONIFIED);
      f.setVisible(true);
      f.toFront();
      f.requestFocus();
      return f;
    });
    try {
      await("Outside window did not gain focus", outside::isActive);
      ui(() -> {
        survivor.addWindowListener(new WindowAdapter() {
          @Override public void windowActivated(WindowEvent e) { activations.incrementAndGet(); }
        });
        IdeEventQueue.getInstance().dispatchEvent(new WindowEvent(closing, WindowEvent.WINDOW_CLOSING));
        return null;
      });
      await("Background editor did not close", () -> windows.size() == 2 && !closing.isDisplayable());
      if (!ui(() -> outside.isActive() && minimized(first) && minimized(survivor)))
        throw new AssertionError("Closing a background window moved focus or restored a minimized window");
      if (activations.get() != 0) throw new AssertionError("The minimized survivor was activated");
      var ids = Files.readAllLines(fixture.resolve("desktops.txt"));
      try (var desktops = ids.size() > 1 ? new FixtureDesktops() : null) {
        ui(() -> {
          if (desktops != null) survivor.setExtendedState(Frame.NORMAL);
          first.setExtendedState(Frame.NORMAL);
          first.toFront();
          first.requestFocus();
          return null;
        });
        await("First editor did not become active", first::isActive);
        if (desktops != null) {
          desktops.moveToOtherDesktop(survivor, ids);
          if (desktops.isCurrent(survivor) || !desktops.isCurrent(outside)) throw new AssertionError("Cross-desktop precondition failed");
        }
        activations.set(0);
        ui(() -> { IdeEventQueue.getInstance().dispatchEvent(new WindowEvent(first, WindowEvent.WINDOW_CLOSING)); return null; });
        await("Foreground first editor did not close", () -> windows.size() == 1 && !first.isDisplayable());
        if (activations.get() != 0 || (desktops == null ? !ui(() -> minimized(survivor)) :
            desktops.isCurrent(survivor) || !desktops.isCurrent(outside)))
          throw new AssertionError("Closing the foreground window activated another LightEdit window or switched desktops");
        Files.writeString(fixture.resolve("desktop-result.txt"), desktops == null ? "PASS: minimized survivor (single desktop)" :
          "PASS: minimized and background close; a non-minimized survivor on a different Windows desktop did not switch desktops");
      }
    } finally { ui(() -> { outside.dispose(); return null; }); }
  }

  private static boolean minimized(JFrame frame) { return (frame.getExtendedState() & Frame.ICONIFIED) != 0; }
}
