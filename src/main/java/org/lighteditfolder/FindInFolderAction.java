package org.lighteditfolder;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.find.FindManager;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.ui.ColoredListCellRenderer;
import com.intellij.ui.SimpleTextAttributes;
import org.jetbrains.annotations.NotNull;

import javax.swing.JList;
import java.awt.Component;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Ctrl+Shift+F inside LightEdit: plain-text search over the current folder, read straight from disk (no index).
 * Lowercase queries ignore case; a query with any uppercase letter matches case exactly.
 */
public final class FindInFolderAction extends LightFolderAction {
  private static final long MAX_FILE_BYTES = 1_500_000;
  private static final int MAX_HITS = 2_000;
  private static final int MAX_LINE_CHARS = 200;

  record Hit(String rel, int line, int column, String text) {
  }

  public FindInFolderAction() {
    super(true);
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    if (FolderFeatures.options().search() == FolderFeatures.Search.OFF) return;
    Project project = e.getProject();
    FolderWindow window = FolderWindows.context(e);
    Path root = window == null ? LightFolder.requireRoot(project) : window.root;
    if (root == null) return;
    Editor editor = e.getData(CommonDataKeys.EDITOR);
    String selected = editor == null ? null : editor.getSelectionModel().getSelectedText();
    boolean replace = "LightFolder.ReplaceInFolder".equals(FolderActionPolicy.id(this));
    open(project, window, e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT), root, selected, replace);
  }

  static void open(Project project, FolderWindow window, Component origin, Path root, String selected, boolean replace) {
    var mode = FolderFeatures.options().search();
    if (mode == FolderFeatures.Search.OFF) return;
    if (replace || mode == FolderFeatures.Search.NATIVE) {
      NativeFolderSearch.open(project, window, origin, root, selected, replace);
      return;
    }
    String question = "찾을 텍스트 (" + root + ")";
    FolderSearchOptions.Query options;
    String query;
    if (mode == FolderFeatures.Search.OPTIONS) {
      var dialog = new FolderSearchOptions(project, window == null ? null : window.panel, root, selected);
      if (!dialog.showAndGet()) return;
      options = dialog.selection();
      query = options.model().getStringToFind();
    } else {
      options = null;
      query = window == null ? Messages.showInputDialog(project, question, "폴더에서 찾기", null, selected, null)
        : Messages.showInputDialog(window.panel, question, "폴더에서 찾기", null, selected, null);
    }
    if (query == null || query.isEmpty()) return;

    List<String> files = LightFolder.listFiles(project, root);
    if (files == null) return;
    List<Hit> hits = ProgressManager.getInstance().runProcessWithProgressSynchronously(
      () -> search(project, root, files, query, options), "찾는 중: " + query, true, project);
    if (hits.isEmpty()) {
      Messages.showInfoMessage(project, "'" + query + "' 를 찾지 못했어요.", "폴더에서 찾기");
      return;
    }

    String title = "'" + query + "' — " + hits.size() + "건" + (hits.size() >= MAX_HITS ? " (처음 " + MAX_HITS + "건만)" : "");
    var popup = JBPopupFactory.getInstance().createPopupChooserBuilder(hits)
      .setTitle(title)
      .setRenderer(new ColoredListCellRenderer<Hit>() {
        @Override
        protected void customizeCellRenderer(@NotNull JList<? extends Hit> list, Hit hit, int index, boolean selectedRow, boolean focus) {
          append(hit.text());
          append("  " + hit.rel() + ":" + (hit.line() + 1), SimpleTextAttributes.GRAYED_ATTRIBUTES);
        }
      })
      .setNamerForFiltering(hit -> hit.rel() + " " + hit.text())
      .setVisibleRowCount(20)
      .setItemChosenCallback(hit -> {
        if (window == null) LightFolder.open(root.resolve(hit.rel()), hit.line(), hit.column());
        else window.open(root.resolve(hit.rel()), hit.line(), hit.column());
      }).createPopup();
    if (window == null) popup.showCenteredInCurrentWindow(project);
    else popup.showInCenterOf(window.panel);
  }

  static List<Hit> search(Project project, Path root, List<String> files, String query, FolderSearchOptions.Query options) {
    boolean ignoreCase = query.equals(query.toLowerCase(Locale.ROOT));
    String needle = ignoreCase ? query.toLowerCase(Locale.ROOT) : query;
    ProgressIndicator indicator = ProgressManager.getInstance().getProgressIndicator();
    List<Hit> hits = new ArrayList<>();
    FindManager finder = options == null ? null : FindManager.getInstance(project);
    for (int i = 0; i < files.size() && hits.size() < MAX_HITS; i++) {
      ProgressManager.checkCanceled();
      if (indicator != null) indicator.setFraction((double)i / files.size());
      String rel = files.get(i);
      if (options != null && !options.mask().value(Path.of(rel).getFileName().toString())) continue;
      byte[] bytes = readText(root.resolve(rel));
      if (bytes == null) continue;
      String[] lines = new String(bytes, StandardCharsets.UTF_8).split("\r?\n", -1);
      for (int line = 0; line < lines.length && hits.size() < MAX_HITS; line++) {
        String text = lines[line];
        if (options != null) {
          int offset = 0;
          while (offset <= text.length() && hits.size() < MAX_HITS) {
            ProgressManager.checkCanceled();
            var match = finder.findString(text, offset, options.model());
            if (!match.isStringFound() || match.getStartOffset() < offset) break;
            hits.add(new Hit(rel, line, match.getStartOffset(), preview(text)));
            offset = Math.max(match.getEndOffset(), match.getStartOffset() + 1);
          }
          continue;
        }
        int column = (ignoreCase ? text.toLowerCase(Locale.ROOT) : text).indexOf(needle);
        if (column >= 0) hits.add(new Hit(rel, line, column, preview(text)));
      }
    }
    return hits;
  }

  /** File contents, or null for files that are too large, binary or unreadable. */
  private static byte[] readText(Path file) {
    try {
      if (Files.size(file) > MAX_FILE_BYTES) return null;
      byte[] bytes = Files.readAllBytes(file);
      int probe = Math.min(bytes.length, 8_000);
      for (int i = 0; i < probe; i++) {
        if (bytes[i] == 0) return null;
      }
      return bytes;
    }
    catch (IOException e) {
      return null; // unreadable files are skipped, like binaries
    }
  }

  private static String preview(String line) {
    String trimmed = line.strip();
    return trimmed.length() > MAX_LINE_CHARS ? trimmed.substring(0, MAX_LINE_CHARS) + "…" : trimmed;
  }
}
