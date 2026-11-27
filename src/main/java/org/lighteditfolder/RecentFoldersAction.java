package org.lighteditfolder;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.List;

/** Switches the LightEdit window to a recently opened folder. */
public final class RecentFoldersAction extends LightFolderAction {
  public RecentFoldersAction() {
    super(false);
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    List<String> recent = LightFolderSettings.getInstance().getRecent();
    if (recent.isEmpty()) {
      Messages.showInfoMessage(e.getProject(), "최근 연 폴더가 없어요. 'LightEdit: 폴더 열기' (Ctrl+Alt+Shift+O) 로 먼저 여세요.", "LightEdit Folder");
      return;
    }
    JBPopupFactory.getInstance().createPopupChooserBuilder(recent)
      .setTitle("최근 폴더")
      .setItemChosenCallback(path -> OpenFolderAction.openAndShowTree(e.getProject(), Path.of(path)))
      .createPopup()
      .showInFocusCenter();
  }
}
