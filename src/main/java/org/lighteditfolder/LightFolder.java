package org.lighteditfolder;

import com.intellij.ide.lightEdit.LightEditService;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Shared helpers: switching the folder, listing it and opening files in the LightEdit window. */
final class LightFolder {
  private LightFolder() {
  }

  /** Makes {@code root} the current folder and brings up the LightEdit window. Returns the LightEdit project. */
  static @Nullable Project switchTo(@NotNull Path root) {
    LightFolderSettings.getInstance().setRoot(root);
    LightEditService service = LightEditService.getInstance();
    service.showEditorWindow();
    return service.getProject();
  }

  /** The current folder, or null after telling the user to pick one first. */
  static @Nullable Path requireRoot(@Nullable Project project) {
    Path root = LightFolderSettings.getInstance().getRoot();
    if (root == null) {
      Messages.showInfoMessage(project, "먼저 'LightEdit: 폴더 열기' (Ctrl+Alt+Shift+O) 로 폴더를 고르세요.", "LightEdit Folder");
    }
    return root;
  }

  /** Lists the folder under a cancellable progress dialog; null if cancelled or unreadable. */
  static @Nullable List<String> listFiles(@Nullable Project project, @NotNull Path root) {
    try {
      return ProgressManager.getInstance().runProcessWithProgressSynchronously(
        () -> FolderFiles.list(root), "파일 목록 읽는 중: " + root.getFileName(), true, project);
    }
    catch (IOException e) {
      Messages.showErrorDialog(project, "폴더를 읽지 못했어요: " + e.getMessage(), "LightEdit Folder");
      return null;
    }
  }

  /** Opens a file in the LightEdit window; {@code line} and {@code column} are 0-based, line -1 keeps the caret where it was. */
  static void open(@NotNull Path file, int line, int column) {
    VirtualFile virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file);
    if (virtualFile == null) return;
    LightEditService service = LightEditService.getInstance();
    service.openFile(virtualFile);
    if (line < 0) return;
    ApplicationManager.getApplication().invokeLater(() -> {
      FileEditor fileEditor = service.getSelectedFileEditor();
      if (!(fileEditor instanceof TextEditor textEditor) || !virtualFile.equals(service.getSelectedFile())) return;
      Editor editor = textEditor.getEditor();
      editor.getCaretModel().moveToLogicalPosition(new LogicalPosition(line, column));
      editor.getScrollingModel().scrollToCaret(ScrollType.CENTER);
      editor.getContentComponent().requestFocusInWindow();
    });
  }
}
