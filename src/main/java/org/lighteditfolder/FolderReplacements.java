package org.lighteditfolder;

import com.intellij.find.FindManager;
import com.intellij.find.FindModel;
import com.intellij.find.impl.FindInProjectUtil;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.UndoConfirmationPolicy;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.BasicUndoableAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.ReadonlyStatusHandler;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.usageView.UsageInfo;
import com.intellij.usages.UsageViewPresentation;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.awt.Component;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Collect every match with IDEA's finder, including matches beyond the popup preview limit.
 * A single undoable command edits live documents; a previously dirty document keeps its unsaved edits. */
final class FolderReplacements {
  private record Edit(VirtualFile file, Document document, long stamp, int start, int end, String replacement) {}

  /** Undo replays actions in reverse; redo runs them forward. Save after the text edits in either direction.
   * Retain document references through the IDE's undo stack, not the window or the search scope. */
  private static final class SaveOnReplay extends BasicUndoableAction {
    private final boolean afterUndo;

    SaveOnReplay(VirtualFile[] files, boolean afterUndo) {
      super(files);
      this.afterUndo = afterUndo;
    }
    @Override public void undo() { if (afterUndo) save(); }
    @Override public void redo() { if (!afterUndo) save(); }

    private void save() {
      var manager = FileDocumentManager.getInstance();
      for (var reference : getAffectedDocuments()) {
        var file = reference.getFile();
        var document = file == null || !file.isValid() ? null : manager.getCachedDocument(file);
        if (document != null) manager.saveDocument(document);
      }
    }
  }

  static void all(Project project, FolderSearchScopeProvider.FolderScope scope, FolderWindow window, Component parent, FindModel model) {
    if (model.getStringToFind().isEmpty()) return;
    var edits = Collections.synchronizedList(new ArrayList<Edit>());
    var invalid = new AtomicReference<IllegalArgumentException>();
    var presentation = FindInProjectUtil.setupProcessPresentation(new UsageViewPresentation());
    try {
      boolean completed = ProgressManager.getInstance().runProcessWithProgressSynchronously(() ->
        FindInProjectUtil.findUsages(model, project, usage -> {
          try {
            Edit edit = prepare(project, scope, model, usage);
            if (edit != null) edits.add(edit);
          } catch (IllegalArgumentException e) { invalid.compareAndSet(null, e); }
          return invalid.get() == null;
        }, presentation), "Replace in Files", true, project, parent instanceof JComponent c ? c : null);
      if (invalid.get() != null) throw invalid.get();
      if (completed) apply(project, scope, window, parent, edits);
    } catch (IllegalArgumentException ex) { Messages.showErrorDialog(parent, ex.getMessage(), "Replace in Files"); }
  }

  static void selected(Project project, FolderSearchScopeProvider.FolderScope scope, FolderWindow window,
                       JComponent parent, FindModel model, List<UsageInfo> selection) {
    if (model.getStringToFind().isEmpty()) return;
    try {
      var edits = ReadAction.compute(() -> selection.stream().map(usage -> prepare(project, scope, model, usage))
        .filter(Objects::nonNull).toList());
      apply(project, scope, window, parent, edits);
    } catch (IllegalArgumentException ex) { Messages.showErrorDialog(parent, ex.getMessage(), "Replace in Files"); }
  }

  private static @Nullable Edit prepare(Project project, FolderSearchScopeProvider.FolderScope scope, FindModel model, UsageInfo usage) {
    var file = usage.getVirtualFile();
    if (file == null || !scope.files.contains(file)) return null;
    Document document = FileDocumentManager.getInstance().getDocument(file);
    var range = usage.getSegment();
    if (document == null || range == null) return null;
    int start = range.getStartOffset(), end = range.getEndOffset();
    var text = document.getImmutableCharSequence();
    var finder = FindManager.getInstance(project);
    if (start < 0 || end > text.length()) return null;
    var match = finder.findString(text, start, model, file);
    if (!match.isStringFound() || match.getStartOffset() != start || match.getEndOffset() != end) return null;
    try {
      String replacement = finder.getStringToReplace(text.subSequence(start, end).toString(), model, start, text);
      return replacement == null ? null : new Edit(file, document, document.getModificationStamp(), start, end, replacement);
    } catch (FindManager.MalformedReplacementStringException ex) { throw new IllegalArgumentException(ex.getMessage(), ex); }
  }

  private static void apply(Project project, FolderSearchScopeProvider.FolderScope scope, FolderWindow window,
                            Component parent, List<Edit> edits) {
    if (edits.isEmpty() || project.isDisposed() || window != null && window.isClosed()) return;
    var byFile = new LinkedHashMap<VirtualFile, List<Edit>>();
    for (Edit edit : edits) byFile.computeIfAbsent(edit.file, key -> new ArrayList<>()).add(edit);
    try {
      Boolean listed = ProgressManager.getInstance().runProcessWithProgressSynchronously(
        () -> scope.stillListed(byFile.keySet()), "바꿀 파일 확인", true, project);
      if (listed == null) return;
      if (!listed) {
        Messages.showInfoMessage(parent, "검색 범위의 파일이 바뀌었습니다. 검색 창을 다시 열어 주세요.", "Replace in Files");
        return;
      }
    } catch (IOException ex) {
      Messages.showErrorDialog(parent, ex.getLocalizedMessage(), "Replace in Files");
      return;
    }
    if (ReadonlyStatusHandler.getInstance(project).ensureFilesWritable(byFile.keySet()).hasReadonlyFiles()) return;
    var manager = FileDocumentManager.getInstance();
    List<Document> save = new ArrayList<>();
    boolean[] stale = {false};
    WriteCommandAction.writeCommandAction(project).withName("Replace in Files").withGlobalUndo()
      .withUndoConfirmationPolicy(UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION).run(() -> {
        // Validate the entire batch before writing the first document.
        for (var entry : byFile.entrySet()) {
          var list = entry.getValue();
          list.sort(Comparator.comparingInt(Edit::start).reversed());
          Document doc = list.getFirst().document;
          if (!scope.includes(entry.getKey()) || !doc.isWritable() || manager.getCachedDocument(entry.getKey()) != doc) { stale[0] = true; return; }
          int last = doc.getTextLength();
          for (Edit edit : list) {
            if (edit.stamp != doc.getModificationStamp() || edit.end > last || doc.getRangeGuard(edit.start, edit.end) != null) {
              stale[0] = true;
              return;
            }
            last = edit.start;
          }
          if (!manager.isDocumentUnsaved(doc)) save.add(doc);
        }
        var origin = window == null ? com.intellij.ide.lightEdit.LightEditService.getInstance().getSelectedFile() : window.selectedFile();
        var doc = origin == null ? null : manager.getCachedDocument(origin);
        if (doc != null) CommandProcessor.getInstance().addAffectedDocuments(project, doc);
        var savedFiles = save.stream().map(manager::getFile).toArray(VirtualFile[]::new);
        var undo = UndoManager.getInstance(project);
        if (savedFiles.length > 0) undo.undoableActionPerformed(new SaveOnReplay(savedFiles, true));
        for (var list : byFile.values()) for (Edit edit : list) edit.document.replaceString(edit.start, edit.end, edit.replacement);
        if (savedFiles.length > 0) undo.undoableActionPerformed(new SaveOnReplay(savedFiles, false));
      });
    if (stale[0]) {
      Messages.showInfoMessage(parent, "검색 후 파일이나 편집 내용이 달라졌습니다. 다시 검색한 뒤 바꿔 주세요.", "Replace in Files");
      return;
    }
    save.forEach(manager::saveDocument);
  }
}
