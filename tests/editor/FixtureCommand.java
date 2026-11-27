package lighteditfixture;

import com.intellij.ide.CliResult;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ApplicationStarter;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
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
        !List.of("first", "restore", "without-git").contains(phase)) return new CliResult(1, "Invalid fixture");
    var app = ApplicationManager.getApplication();
    app.executeOnPooledThread(() -> {
      try {
        exercise(fixture, phase);
        Files.writeString(fixture.resolve(phase + ".ok"), Long.toString(ProcessHandle.current().pid()));
      } catch (Throwable failure) {
        var trace = new StringWriter();
        failure.printStackTrace(new PrintWriter(trace));
        try { Files.writeString(fixture.resolve(phase + ".error"), trace.toString()); } catch (IOException ignored) {}
      } finally {
        app.invokeLater(() -> app.exit(false, true, false));
      }
    });
    return new CliResult(0, null);
  }

  private static <T> T ui(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    ApplicationManager.getApplication().invokeLater(task);
    return task.get(30, TimeUnit.SECONDS);
  }

  private static Object field(Object obj, String name) throws ReflectiveOperationException {
    var f = obj.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(obj);
  }

  private static Object call(Object obj, String name, Class<?>[] types, Object... values) throws ReflectiveOperationException {
    var method = obj.getClass().getDeclaredMethod(name, types);
    method.setAccessible(true);
    return method.invoke(obj, values);
  }

  private static Object call(Object obj, String name) throws ReflectiveOperationException {
    return call(obj, name, new Class<?>[0]);
  }

  private static void await(String reason, Callable<Boolean> check) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    while (System.nanoTime() < end) {
      if (ui(check)) return;
      Thread.sleep(200);
    }
    throw new AssertionError(reason);
  }

  @SuppressWarnings("unchecked")
  private static Map<Path, Object> windows() throws Exception {
    Class<?> service = Class.forName("org.lighteditfolder.FolderWindows", true, FixtureCommand.class.getClassLoader());
    return (Map<Path, Object>)field(ApplicationManager.getApplication().getService(service), "windows");
  }

  private static void exercise(Path root, String phase) throws Exception {
    List<Path> folders = Files.readAllLines(root.resolve("folders.txt")).stream().map(Path::of).toList();
    await("Expected independent folders in this JVM", () -> windows().keySet().equals(new HashSet<>(folders)) &&
        windows().values().stream().allMatch(w -> {
          try { return ((JFrame)field(w, "frame")).isShowing(); } catch (Exception e) { throw new RuntimeException(e); }
        }));
    var first = ui(() -> windows().get(folders.get(0)));
    var second = ui(() -> windows().get(folders.get(1)));
    ui(() -> {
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
  }
}
