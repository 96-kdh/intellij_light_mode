package lighteditfixture;

import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.VirtualFile;
import javax.swing.*;
import javax.swing.tree.TreePath;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

import static lighteditfixture.FixtureCommand.*;
import static lighteditfixture.TreeContextChecks.*;

/** Uses the Project header menu and the real editor in the isolated release fixture. */
final class IgnoredTreeChecks {
  private static final String GENERATED = "generated local";
  private static final String LAYER = GENERATED + "/한 단계";
  static final String SAVED = "fixture-edit-for-ignored-tree";

  static void run(Path root, Object window, Object other) throws Exception {
    Path local = Files.writeString(root.resolve(".env.local"), "fixture");
    Files.writeString(root.resolve(".gitignore"), ".env.local\n*.dev-local\ngenerated local/\n");
    Path deep = Files.createDirectories(root.resolve(LAYER));
    Files.writeString(Files.createDirectories(root.resolve("kept folder/inner")).resolve("searchable.txt"), "fixture");
    for (int i = 0; i < 100; i++) Files.writeString(deep.resolve(i + ".txt"), "fixture");
    Object side = field(window, "side");
    var tree = (JTree)field(side, "tree");
    ui(() -> { call(side, "load", new Class<?>[]{Path.class}, root); return null; });
    await("Default tree missed the tracked file", () -> nodes(side).containsKey("kept.dev-local") && nodes(side).containsKey(".gitignore"));
    option(other, true, true);
    option(window, true, false);
    await("Ignored files did not appear", () -> nodes(side).containsKey(".env.local") && nodes(side).containsKey(GENERATED));
    ui(() -> {
      if (nodes(side).containsKey(".git") || nodes(side).containsKey(LAYER) ||
          !(boolean)call(nodes(side).get(".env.local").getUserObject(), "ignored") ||
          (boolean)call(nodes(side).get("kept.dev-local").getUserObject(), "ignored"))
        throw new AssertionError("Wrong ignore status or eager descent");
      // Files Git keeps are listed before any expansion, so typing a name in the tree finds them.
      if (!nodes(side).containsKey("kept folder/inner/searchable.txt")) throw new AssertionError("Collapsed tracked folder was not listed");
      tree.expandPath(new TreePath(nodes(side).get(GENERATED).getPath()));
      return null;
    });
    await("First ignored level missing", () -> nodes(side).containsKey(LAYER));
    ui(() -> {
      if (nodes(side).containsKey(LAYER + "/0.txt")) throw new AssertionError("Nested directory was read before expansion");
      tree.expandPath(new TreePath(nodes(side).get(LAYER).getPath()));
      return null;
    });
    await("Ignored children missing", () -> nodes(side).containsKey(LAYER + "/99.txt"));
    ui(() -> {
      tree.collapsePath(new TreePath(nodes(side).get(GENERATED).getPath()));
      if (nodes(side).containsKey(LAYER) || nodes(side).containsKey(LAYER + "/0.txt")) throw new AssertionError("Collapsed descendants retained");
      return null;
    });
    select(side, tree, ".env.local");
    ui(() -> { key(tree, KeyEvent.VK_ENTER); return null; });
    await("Tree did not open the ignored file", () -> call(window, "selectedFile") instanceof VirtualFile f && local.equals(f.toNioPath()));
    ui(() -> {
      var doc = FileDocumentManager.getInstance().getDocument((VirtualFile)call(window, "selectedFile"));
      WriteAction.run(() -> doc.setText(SAVED));
      call(window, "saveSelected");
      return null;
    });
    if (!Files.readString(local).equals(SAVED)) throw new AssertionError("Ignored file edit not saved");
    Object backend = call(field(window, "git"), "backend");
    Object snapshot = call(backend, "read", new Class<?>[]{Path.class, Set.class}, root, Set.of(local));
    if (((Map<?,?>)call(snapshot, "changes")).containsKey(local)) throw new AssertionError("Ignored file appeared in Changes");
    option(window, true, true);
    await("Disabling the tree option left ignored entries", () -> !nodes(side).containsKey(".env.local") && !nodes(side).containsKey(GENERATED));
    option(window, false, true);
    await("Ignored tree did not reopen", () -> nodes(side).containsKey(".env.local"));
  }

  static void restored(Object window, Object other) throws Exception {
    option(other, false, false);
    option(window, true, false);
    await("Per-folder choice did not survive IDE restart", () -> nodes(field(window, "side")).containsKey(".env.local"));
  }

  private static void option(Object window, boolean expected, boolean toggle) throws Exception {
    ui(() -> {
      call(window, "activate");
      var side = (JPanel)field(window, "side");
      if (!side.isShowing()) call(window, "toggleTree");
      var options = findOptions(side);
      if (options == null) throw new AssertionError("Missing tree options button");
      options.doClick();
      var menu = MenuSelectionManager.defaultManager();
      for (var element : menu.getSelectedPath()) {
        if (!(element instanceof JPopupMenu popup)) continue;
        for (var child : popup.getComponents()) {
          if (!(child instanceof JCheckBoxMenuItem box) || !box.getText().equals("Git 무시 항목 표시")) continue;
          if (box.isSelected() != expected) throw new AssertionError("Unexpected per-project tree preference");
          menu.clearSelectedPath();
          if (toggle) box.doClick();
          return null;
        }
      }
      throw new AssertionError("Missing Git ignore checkbox");
    });
  }

  private static JButton findOptions(Component c) {
    if (c instanceof JButton b && "폴더 트리 옵션".equals(b.getToolTipText())) return b;
    if (c instanceof Container p) for (var child : p.getComponents()) {
      var found = findOptions(child);
      if (found != null) return found;
    }
    return null;
  }
}
