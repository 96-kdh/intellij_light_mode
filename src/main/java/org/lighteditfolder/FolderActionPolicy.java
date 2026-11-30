package org.lighteditfolder;

import com.intellij.ide.lightEdit.LightEdit;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.actionSystem.ex.AnActionListener;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.options.ex.Settings;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/** The platform checks SKIP_ACTION_EXECUTION after beforeActionPerformed, including for Find Action and menus. */
public final class FolderActionPolicy implements AnActionListener, ActionPromoter {
  private static final Key<Boolean> BLOCKED_HERE = Key.create("LightEditFolder.blockedAction");

  static String id(AnAction action) {
    var manager = ActionManager.getInstance();
    String id = manager.getId(action);
    while (id == null && action instanceof AnActionWrapper wrap) {
      action = wrap.getDelegate();
      id = manager.getId(action);
    }
    return id;
  }

  @Override public void beforeActionPerformed(@NotNull AnAction action, @NotNull AnActionEvent event) {
    if (!LightEdit.owns(event.getProject())) return;
    var options = FolderFeatures.options();
    if (options.disabledActions().isEmpty() || options.allows(id(action)) || Settings.KEY.getData(event.getDataContext()) != null) return;
    var p = event.getPresentation();
    if (!Boolean.TRUE.equals(p.getClientProperty(ActionUtil.SKIP_ACTION_EXECUTION))) {
      p.putClientProperty(BLOCKED_HERE, true);
      p.putClientProperty(ActionUtil.SKIP_ACTION_EXECUTION, true);
    }
  }

  @Override public void afterActionPerformed(@NotNull AnAction action, @NotNull AnActionEvent event, @NotNull AnActionResult result) {
    var p = event.getPresentation();
    if (Boolean.TRUE.equals(p.getClientProperty(BLOCKED_HERE))) {
      p.putClientProperty(BLOCKED_HERE, null);
      p.putClientProperty(ActionUtil.SKIP_ACTION_EXECUTION, null);
    }
  }

  @Override public List<AnAction> suppress(@NotNull List<? extends AnAction> actions, @NotNull DataContext context) {
    if (!LightEdit.owns(CommonDataKeys.PROJECT.getData(context))) return List.of();
    var options = FolderFeatures.options();
    if (options.disabledActions().isEmpty() || Settings.KEY.getData(context) != null) return List.of();
    return actions.stream().filter(action -> !options.allows(id(action))).map(AnAction.class::cast).toList();
  }
}
