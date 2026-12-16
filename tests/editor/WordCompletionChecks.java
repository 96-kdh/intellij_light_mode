package lighteditfixture;

import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.fileEditor.FileEditorManager;

import javax.swing.JFrame;
import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static lighteditfixture.FixtureCommand.*;
import static lighteditfixture.NativeSearchChecks.key;

/** Exercise IDEA's real lookup, insertion, undo and cancellation through LightEdit. */
final class WordCompletionChecks {
  static void run(Object window, Path saved) throws Exception {
    var root = saved.getParent();
    check(window, root.resolve("complete.py"), "print(1)\nret", Set.of("return"), "print(1)\nreturn");
    check(window, root.resolve("complete.ts"), "inte", Set.of("interface"), null);
    check(window, root.resolve("complete.TSX"), "const userCard = userCard;\nconst userList = 1;\nuser",
      Set.of("userCard", "userList"), null);
    check(window, root.resolve("complete.jsx"), "func", Set.of("function"), null);
    check(window, root.resolve("complete.js"), "const $total = 42;\n$to", Set.of("$total"), null);
    check(window, root.resolve("bounded.mts"), "const sampleFar = 1;\n" + "// padding\n".repeat(12_000)
      + "const sampleNear = 2;\nsamp", Set.of("sampleNear"), null);
    String env = "# SAMPLE_COMMENT=ignored\nSAMPLE_KEY=SAMPLE_PRIVATE\nexport SAMPLE_NAME = \"line one\n"
      + "SAMPLE_HIDDEN=ignored\nline three\"\nSAMPLE_KEY=1\nSAMP";
    check(window, root.resolve(".env"), env, Set.of("SAMPLE_KEY", "SAMPLE_NAME"), null);
    check(window, root.resolve(".env.test.local"), env, Set.of("SAMPLE_KEY", "SAMPLE_NAME"), null);
    ui(() -> { call(window, "open", new Class<?>[]{Path.class, int.class, int.class}, saved, 0, 0); return null; });
  }

  private static void check(Object window, Path file, String original, Set<String> expected, String completed) throws Exception {
    Files.writeString(file, original);
    var editor = ui(() -> {
      call(window, "open", new Class<?>[]{Path.class, int.class, int.class}, file, 0, 0);
      call(window, "activate");
      var ed = (Editor)call(window, "editor");
      FileEditorManager.getInstance(ed.getProject()).runWhenLoaded(ed, () -> {
        ed.getCaretModel().moveToOffset(original.length());
        ed.getScrollingModel().scrollToCaret(ScrollType.CENTER);
      });
      ed.getContentComponent().requestFocusInWindow();
      return ed;
    });
    var target = editor.getContentComponent();
    // IDEA hides the lookup when its anchor is outside the viewport.
    await("Caret is not visible in " + file, () -> target.isFocusOwner()
      && editor.getCaretModel().getOffset() == original.length()
      && editor.getScrollingModel().getVisibleArea().contains(editor.offsetToXY(original.length())));
    ui(() -> {
      if (file.getFileName().toString().endsWith(".ts")) {
        var edit = editorMenu((JFrame)field(window, "frame")).getMenu(1);
        var item = edit.getItem(edit.getItemCount() - 1);
        if (!item.getText().equals("Basic Completion")) throw new AssertionError("Missing Edit menu action");
        item.doClick();
      } else key(target, KeyEvent.VK_SPACE, KeyEvent.CTRL_DOWN_MASK);
      return null;
    });
    await("Missing suggestions for " + file, () -> {
      var lookup = LookupManager.getActiveLookup(editor);
      if (lookup == null || lookup.getCurrentItem() == null) return false;
      var items = lookup.getItems().stream().map(LookupElement::getLookupString).toList();
      if (!expected.containsAll(items) || items.stream().distinct().count() != items.size())
        throw new AssertionError("Unexpected completion in " + file + " " + items);
      return items.containsAll(expected);
    });
    ui(() -> { key(target, completed == null ? KeyEvent.VK_ESCAPE : KeyEvent.VK_ENTER, 0); return null; });
    await("Lookup stayed open", () -> LookupManager.getActiveLookup(editor) == null);
    if (completed != null) {
      await("Enter did not replace the prefix", () -> editor.getDocument().getText().equals(completed));
      ui(() -> { key(target, KeyEvent.VK_Z, KeyEvent.CTRL_DOWN_MASK); return null; });
    }
    await("Cancel or undo changed text in " + file, () -> editor.getDocument().getText().equals(original));
    ui(() -> { call(window, "closeSelected"); return null; });
  }
}
