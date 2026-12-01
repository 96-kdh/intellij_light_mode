package org.lighteditfolder;

import com.intellij.icons.AllIcons;
import com.intellij.ide.IdeBundle;
import com.intellij.ide.RecentProject;
import com.intellij.ide.RecentProjectStatus;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.WelcomeScreenTab;
import com.intellij.openapi.wm.WelcomeScreen;
import com.intellij.openapi.wm.WelcomeTabFactory;
import com.intellij.openapi.wm.impl.welcomeScreen.TabbedWelcomeScreen.DefaultWelcomeScreenTab;
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeScreenUIManager;
import com.intellij.openapi.wm.impl.welcomeScreen.recentProjects.*;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.util.ui.JBUI;

import javax.swing.*;
import java.awt.BorderLayout;
import java.io.IOException;
import java.util.List;

/** Use the platform's filtering, renderer, keyboard and mouse handling, with folder-only project rows. */
final class FolderWelcomeProjects implements WelcomeTabFactory {
  WelcomeScreenTab tab;
  private RecentProjectFilteringTree tree;
  private List<RecentProjectTreeItem> items = List.of();
  private int revision;

  @Override public List<WelcomeScreenTab> createWelcomeTabs(WelcomeScreen screen, Disposable parent) {
    tab = new DefaultWelcomeScreenTab(IdeBundle.message("welcome.screen.projects.title")) {
      @Override protected JComponent buildComponent() { return panel(parent); }
    };
    return List.of(tab);
  }

  private JComponent panel(Disposable parent) {
    var background = WelcomeScreenUIManager.getProjectsBackground();
    tree = RecentProjectPanelComponentFactory.createComponent(parent, List.of(() -> items), background);
    var list = tree.getComponent();
    list.setTransferHandler(FolderWelcomeProvider.FOLDER_DROP);
    Disposer.register(parent, () -> { revision++; tree = null; });
    var filter = tree.installSearchField();
    filter.getTextEditor().putClientProperty("JTextField.Search.Icon", AllIcons.Actions.Search);
    var manager = ActionManager.getInstance();
    var action = manager.getAction("WelcomeScreen.OpenProject");
    var open = new JButton(action.getTemplatePresentation().getText(), AllIcons.Welcome.Open);
    open.addActionListener(e -> manager.tryToExecute(action, null, open, ActionPlaces.WELCOME_SCREEN, true));
    var header = JBUI.Panels.simplePanel(filter).addToRight(open).andTransparent();
    header.setBorder(JBUI.Borders.emptyBottom(10));
    var content = JBUI.Panels.simplePanel(ScrollPaneFactory.createScrollPane(list, true));
    content.setBackground(background);
    content.setBorder(JBUI.Borders.empty(13, 12));
    content.add(header, BorderLayout.NORTH);
    content.setTransferHandler(FolderWelcomeProvider.FOLDER_DROP);
    refresh();
    return content;
  }

  void refresh() {
    if (tree == null) return;
    int request = ++revision;
    var app = ApplicationManager.getApplication();
    app.executeOnPooledThread(() -> {
      var rows = RecentCatalog.entries().stream().<RecentProjectTreeItem>map(entry ->
        new ProviderRecentProjectItem(entry.folder().toString(), new Row(entry))).toList();
      app.invokeLater(() -> {
        if (request != revision) return;
        items = rows;
        tree.updateTree();
        if (tree.getTree().getSelectionCount() == 0 && !items.isEmpty()) tree.getTree().setSelectionRow(0);
      });
    });
  }

  private final class Row implements RecentProject {
    private final RecentCatalog.Entry entry;
    Row(RecentCatalog.Entry entry) { this.entry = entry; }
    public String getDisplayName() { return entry.name(); }
    public String getProjectPath() { return entry.folder().toString(); }
    public String getProjectId() { return getProjectPath(); }
    public String getProviderName() { return "LightEdit"; }
    public String getProviderPath() { return null; }
    public String getBranchName() { return null; }
    public Long getActivationTimestamp() { return null; }
    public Icon getIcon() { return null; }
    public Icon getProviderIcon() { return null; }
    public RecentProjectStatus getStatus() { return new RecentProjectStatus(false, null, null); }
    public List<AnAction> getAdditionalActions() { return List.of(); }
    public boolean canOpenProject() { return true; }
    public void openProject(AnActionEvent e) { FolderWelcomeProvider.open(List.of(entry.folder())); }
    public void removeFromRecent() {
      try { LegacySession.hideRecent(entry.folder()); refresh(); }
      catch (IOException e) { Messages.showErrorDialog(e.getLocalizedMessage(), "LightEdit"); }
    }
  }
}
