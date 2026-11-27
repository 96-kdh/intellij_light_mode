package org.lighteditfolder;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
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
    Project project = e.getProject();
    FolderWindow window = FolderWindows.context(e);
    Path root = window == null ? LightFolder.requireRoot(project) : window.root;
    if (root == null) return;
    Editor editor = e.getData(CommonDataKeys.EDITOR);
    String selected = editor == null ? null : editor.getSelectionModel().getSelectedText();
    String question = "찾을 텍스트 (" + root + ")";
    String query = window == null ? Messages.showInputDialog(project, question, "폴더에서 찾기", null, selected, null)
      : Messages.showInputDialog(window.panel, question, "폴더에서 찾기", null, selected, null);
    if (query == null || query.isEmpty()) return;

    List<String> files = LightFolder.listFiles(project, root);
    if (files == null) return;
    List<Hit> hits = ProgressManager.getInstance().runProcessWithProgressSynchronously(
      () -> search(root, files, query), "찾는 중: " + query, true, project);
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

  private static List<Hit> search(Path root, List<String> files, String query) {
    boolean ignoreCase = query.equals(query.toLowerCase(Locale.ROOT));
    String needle = ignoreCase ? query.toLowerCase(Locale.ROOT) : query;
    ProgressIndicator indicator = ProgressManager.getInstance().getProgressIndicator();
    List<Hit> hits = new ArrayList<>();
    for (int i = 0; i < files.size() && hits.size() < MAX_HITS; i++) {
      ProgressManager.checkCanceled();
      if (indicator != null) indicator.setFraction((double)i / files.size());
      String rel = files.get(i);
      byte[] bytes = readText(root.resolve(rel));
      if (bytes == null) continue;
      String[] lines = new String(bytes, StandardCharsets.UTF_8).split("\r?\n", -1);
      for (int line = 0; line < lines.length && hits.size() < MAX_HITS; line++) {
        String text = lines[line];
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
