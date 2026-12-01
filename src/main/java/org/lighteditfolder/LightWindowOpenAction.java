package org.lighteditfolder;

import com.intellij.ide.actions.OpenFileAction;
import com.intellij.ide.lightEdit.LightEdit;
import com.intellij.ide.lightEdit.LightEditUtil;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionWrapperUtil;
import com.intellij.openapi.actionSystem.OverridingAction;
import com.intellij.openapi.actionSystem.impl.ActionManagerImpl;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;

/** The LightEdit File menu resolves the standard OpenFile action by ID. */
public final class LightWindowOpenAction extends OpenFileAction implements OverridingAction {
  /** Preserve the platform's Welcome-specific presentation and keymap, including in the ordinary IDE. */
  public static final class Welcome extends OpenFileAction implements OverridingAction {
    @Override public void update(@NotNull AnActionEvent event) {
      var manager = (ActionManagerImpl)ActionManager.getInstance();
      ActionWrapperUtil.update(event, this, manager.getBaseAction(this));
    }

    @Override public void actionPerformed(@NotNull AnActionEvent event) {
      if (FolderWelcomeProvider.isContext(event)) FolderWelcomeProvider.choose();
      else super.actionPerformed(event);
    }
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent event) {
    if (FolderWelcomeProvider.isContext(event)) { FolderWelcomeProvider.choose(); return; }
    Project project = event.getProject();
    FolderWindow window = FolderWindows.context(event);
    if (window != null) { window.choose(); return; }
    if (project == null || !LightEdit.owns(project)) {
      super.actionPerformed(event);
      return;
    }
    FileChooserDescriptor descriptor = new FileChooserDescriptor(true, true, false, false, false, true);
    descriptor.setTitle("LightEdit — 파일 또는 폴더 열기");
    Path root = LightFolderSettings.getInstance().getRoot();
    VirtualFile selected = root == null ? null : LocalFileSystem.getInstance().findFileByNioFile(root);
    FileChooser.chooseFiles(descriptor, project, selected, files -> {
      for (VirtualFile file : files) {
        if (file.isDirectory()) {
          OpenFolderAction.openAndShowTree(project, file.toNioPath());
        }
        else {
          LightEditUtil.markUnknownFileTypeAsPlainTextIfNeeded(project, file);
          OpenFileAction.openFile(file, project);
        }
      }
    });
  }
}
