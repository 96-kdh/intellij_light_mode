package lighteditfixture;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.fileChooser.FileChooserDialog;
import com.intellij.openapi.fileChooser.impl.FileChooserUtil;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.options.advanced.AdvancedSettings;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.wm.impl.welcomeScreen.FlatWelcomeFrame;
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame;
import com.intellij.openapi.wm.impl.welcomeScreen.recentProjects.ProviderRecentProjectItem;
import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import java.awt.Component;
import java.awt.Container;
import java.awt.Window;
import java.awt.datatransfer.*;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import static lighteditfixture.FixtureCommand.*;

final class WelcomeChecks {
  private static <T extends Component> T find(Component c, Class<T> type, Predicate<T> match) {
    if (c.isShowing() && type.isInstance(c) && match.test(type.cast(c))) return type.cast(c);
    if (c instanceof Container parent) for (var child : parent.getComponents()) {
      var result = find(child, type, match);
      if (result != null) return result;
    }
    return null;
  }

  private static FlatWelcomeFrame welcome() { return (FlatWelcomeFrame)WelcomeFrame.getInstance(); }

  private static void reopen() throws Exception {
    // The cold test uses the icon. For warm launches, wait for the single-instance command itself to finish.
    var exe = Path.of(PathManager.getBinPath(), "idea64.exe");
    var process = new ProcessBuilder(exe.toString(), "lightedit-folders").start();
    if (!process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS) || process.exitValue() != 0)
      throw new AssertionError("Icon activation failed");
    await("Native welcome did not reopen", () -> welcome() != null && welcome().isShowing());
  }

  static void run(List<Path> folders) throws Exception {
    await("Cold launch did not show exactly one native welcome", () -> welcome() != null && welcome().isShowing()
      && java.util.Arrays.stream(Window.getWindows()).filter(w -> w instanceof FlatWelcomeFrame && w.isShowing()).count() == 1);
    if (!ui(() -> windows().isEmpty())) throw new AssertionError("Welcome opened an editor before selection");
    // Activate an ordinary IDEA recent through the same Enter binding as the stock recent-project tree.
    await("Missing regular IDEA recent or Enter action", () -> {
      JTree tree = find(welcome(), JTree.class, t -> {
        for (int i = 0; i < t.getRowCount(); i++) {
          var row = (DefaultMutableTreeNode)t.getPathForRow(i).getLastPathComponent();
          if (row.getUserObject() instanceof ProviderRecentProjectItem item && folders.get(2).equals(Path.of(item.getProjectPath()))) {
            t.setSelectionRow(i); return true;
          }
        }
        return false;
      });
      if (tree == null) return false;
      var binding = KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0);
      var action = tree.getActionForKeyStroke(binding);
      if (action == null) return false;
      action.actionPerformed(new ActionEvent(tree, ActionEvent.ACTION_PERFORMED, "Enter"));
      return true;
    });
    await("Recent did not open in LightEdit", () -> windows().containsKey(folders.get(2)) && welcome() == null);
    reopen();
    var before = ui(WelcomeChecks::welcome);
    reopen();
    if (before != ui(WelcomeChecks::welcome)) throw new AssertionError("Repeated icon created a second welcome");
    ui(() -> { before.dispatchEvent(new WindowEvent(before, WindowEvent.WINDOW_CLOSING)); return null; });
    await("Closing Welcome affected an open editor", () -> welcome() == null && windows().size() == 1);

    reopen();
    ui(() -> {
      // Exercise the IDEA implementation without sending keystrokes to an OS dialog on the user's desktop.
      AdvancedSettings.setBoolean("ide.ui.native.file.chooser", false);
      Registry.get("ide.ui.new.file.chooser").setValue(false);
      FileChooserUtil.setLastOpenedFile(null, folders.get(0));
      String text = ActionManager.getInstance().getAction("WelcomeScreen.OpenProject").getTemplatePresentation().getText();
      JButton open = find(welcome(), JButton.class, b -> text.equals(b.getText()));
      if (open == null) throw new AssertionError("Missing native Open button");
      SwingUtilities.invokeLater(open::doClick);
      return null;
    });
    await("Native folder chooser did not accept Open", () -> {
      for (Window w : Window.getWindows()) if (w instanceof JDialog d && d.isShowing()) {
        if (!(DialogWrapper.findInstance(d.getRootPane()) instanceof FileChooserDialog)) continue;
        JButton ok = d.getRootPane().getDefaultButton();
        if (ok != null && ok.isEnabled()) { ok.doClick(); return true; }
      }
      return false;
    }, true);
    await("Open did not use the selected LightEdit folder", () -> windows().containsKey(folders.get(0)) && welcome() == null);
    reopen();
    ui(() -> {
      var files = List.of(folders.get(1).toFile(), folders.get(2).toFile());
      var transfer = new Transferable() {
        public DataFlavor[] getTransferDataFlavors() { return new DataFlavor[]{DataFlavor.javaFileListFlavor}; }
        public boolean isDataFlavorSupported(DataFlavor flavor) { return flavor.equals(DataFlavor.javaFileListFlavor); }
        public Object getTransferData(DataFlavor flavor) { return files; }
      };
      var pane = welcome().getRootPane();
      if (!pane.getTransferHandler().importData(new TransferHandler.TransferSupport(pane, transfer)))
        throw new AssertionError("Folder drop was rejected");
      return null;
    });
    await("Drop or deduplication failed", () -> windows().size() == 3 && windows().keySet().containsAll(folders) && welcome() == null);
    ui(() -> { checkWindowChrome(); return null; });
    if (ui(() -> ProjectManager.getInstance().getOpenProjects().length) != 0
        || folders.stream().anyMatch(p -> Files.exists(p.resolve(".idea")))) throw new AssertionError("Welcome opened a full project");
    reopen();
    ui(() -> {
      for (var editor : windows().values()) {
        var frame = (JFrame)field(editor, "frame");
        frame.dispatchEvent(new WindowEvent(frame, WindowEvent.WINDOW_CLOSING));
      }
      return null;
    });
    await("Closing all editors shut down the open Welcome", () -> windows().isEmpty() && welcome() != null && welcome().isShowing());
  }
}
