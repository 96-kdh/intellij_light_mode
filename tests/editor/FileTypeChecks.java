package lighteditfixture;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileTypes.FileTypeRegistry;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.tabs.TabInfo;

import javax.swing.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static lighteditfixture.FixtureCommand.*;
import static lighteditfixture.TreeContextChecks.nodes;

/** Inspect the actual tree renderer, tab and syntax tokens in the isolated Light profile. */
final class FileTypeChecks {
  private record Sample(String name, String label, String code) {}

  static void run(Object window, Path saved) throws Exception {
    var examples = List.of(
      new Sample(".env", "Dotenv", "MODE='demo'\n# note"),
      new Sample(".env.production.local", "Dotenv", "MODE='demo'\n# note"),
      new Sample("api.js", "JavaScript", "const data = 'sample'; // demo"),
      new Sample("api.mjs", "JavaScript", "export const data = 'sample';"),
      new Sample("Badge.jsx", "JavaScript (JSX)", "const Badge = () => <b>demo</b>;"),
      new Sample("models.d.ts", "TypeScript", "export interface User { name: string }"),
      new Sample("App.TSX", "TypeScript (TSX)", "export const App = () => <p>demo</p>;"),
      new Sample("main.py", "Python", "def message():\n    return 'demo'"),
      new Sample("App.vue", "Vue", "<template><p>demo</p></template>"),
      new Sample("Dockerfile.dev", "Dockerfile", "FROM alpine\nRUN echo demo"),
      new Sample("data.json", "JSON", "{\"ok\": true}"),
      new Sample("notes.unknown_example", null, "MODE='demo'\n# note"));
    Path root = saved.getParent();
    var side = field(window, "side");
    var tree = (JTree)field(side, "tree");
    var language = (JLabel)field(window, "language");
    for (var sample : examples) Files.writeString(root.resolve(sample.name), sample.code);
    ui(() -> { call(side, "load", new Class<?>[]{Path.class}, root); return null; });
    await("Missing sample files", () -> {
      var entries = nodes(side);
      return examples.stream().allMatch(sample -> entries.containsKey(sample.name));
    });
    for (var sample : examples) {
      var file = ui(() -> {
        var node = nodes(side).get(sample.name);
        var renderer = tree.getCellRenderer().getTreeCellRendererComponent(tree, node, false, false, true, 0, false);
        var icon = ((SimpleColoredComponent)renderer).getIcon();
        if (icon == null || icon == AllIcons.FileTypes.Unknown || (icon == AllIcons.FileTypes.Text) != (sample.label == null))
          throw new AssertionError("Wrong tree icon for " + sample.name + ": " + icon);
        if (sample.name.equals("data.json") && icon != FileTypeRegistry.getInstance().getFileTypeByFileName(sample.name).getIcon())
          throw new AssertionError("Replaced native JSON icon");
        call(window, "open", new Class<?>[]{Path.class, int.class, int.class}, root.resolve(sample.name), 0, 0);
        var current = (VirtualFile)call(window, "selectedFile");
        var tab = (TabInfo)((Map<?,?>)field(window, "open")).get(current);
        if (!current.getName().equals(sample.name) || tab.getIcon() != icon || !language.isShowing()
            || (sample.label != null && !sample.label.equals(language.getText())))
          throw new AssertionError("Wrong tab or language for " + sample.name + ": " + language.getText());
        return current;
      });
      if (sample.label != null) {
        await("No syntax coloring for " + sample.name, () -> colored(window));
      } else {
        ui(() -> { WriteAction.run(() -> file.rename(FileTypeChecks.class, ".env.test")); return null; });
        await("Renaming an open file did not refresh its language and syntax", () ->
          language.getText().equals("Dotenv") && colored(window));
      }
      ui(() -> { call(window, "closeSelected"); return null; });
    }
    ui(() -> { call(window, "open", new Class<?>[]{Path.class, int.class, int.class}, saved, 0, 0); return null; });
  }

  private static boolean colored(Object window) throws Exception {
    var it = ((Editor)call(window, "editor")).getHighlighter().createIterator(0);
    if (it.atEnd()) return false;
    var first = it.getTextAttributes();
    while (!it.atEnd()) {
      if (!first.equals(it.getTextAttributes())) return true;
      it.advance();
    }
    return false;
  }
}
