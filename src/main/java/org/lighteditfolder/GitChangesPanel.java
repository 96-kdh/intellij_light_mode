package org.lighteditfolder;

import com.intellij.diff.DiffManager;
import com.intellij.diff.DiffRequestFactory;
import com.intellij.diff.DiffRequestPanel;
import com.intellij.diff.requests.MessageDiffRequest;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ColoredTreeCellRenderer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.TreeSpeedSearch;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.tree.*;
import java.awt.BorderLayout;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Objects;

/** One reusable native diff viewer for the selected change in this window. Only visible panels build a change tree. */
final class GitChangesPanel extends JPanel {
  static final DataKey<GitReview.Item> SELECTION = DataKey.create("LightFolder.SelectedGitChange");
  private final FolderWindow window;
  private final ChangeTree tree = new ChangeTree();
  private final Timer loadDelay = new Timer(100, e -> loadPreview());
  private final Timer poll;
  private final Timer dirtyCheck;
  private @Nullable FolderGit.Snapshot displayed;
  private @Nullable GitReview.Item selected;
  private @Nullable Disposable previewLife;
  private @Nullable DiffRequestPanel preview;
  private @Nullable EmptyProgressIndicator reading;
  private final JBLabel previewTitle = new JBLabel();
  private boolean rebuilding;

  GitChangesPanel(FolderWindow window) {
    super(new BorderLayout());
    this.window = window;
    tree.setRootVisible(false);
    tree.setShowsRootHandles(true);
    tree.getSelectionModel().setSelectionMode(TreeSelectionModel.SINGLE_TREE_SELECTION);
    tree.setCellRenderer(new ColoredTreeCellRenderer() {
      @Override public void customizeCellRenderer(@NotNull JTree t, Object value, boolean sel, boolean expanded, boolean leaf, int row, boolean focus) {
        Object user = ((DefaultMutableTreeNode)value).getUserObject();
        if (user instanceof GitReview.Item item) {
          setIcon(FileTypeManager.getInstance().getFileTypeByFileName(item.path().getFileName().toString()).getIcon());
          append(item.path().getFileName().toString(), sel ? SimpleTextAttributes.REGULAR_ATTRIBUTES :
            new SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, item.color().getColor()));
          String dir = window.root.relativize(item.path().getParent()).toString();
          String detail = item.before().equals(item.path()) ? item.kind() : item.kind() + " · " + window.root.relativize(item.before());
          append("   " + (dir.isEmpty() ? "" : dir + "  ·  ") + detail + (item.unsaved() ? "  ·  저장 전" : ""), SimpleTextAttributes.GRAYED_ATTRIBUTES);
        } else if (user instanceof GitReview.Group group) {
          setIcon(AllIcons.Nodes.Folder);
          append(group.title + " (" + ((DefaultMutableTreeNode)value).getChildCount() + ")", SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES);
        }
      }
    });
    TreeSpeedSearch.installOn(tree, true, path -> {
      Object user = ((DefaultMutableTreeNode)path.getLastPathComponent()).getUserObject();
      return user instanceof GitReview.Item row ? window.root.relativize(row.path()).toString() : user.toString();
    });
    tree.addTreeSelectionListener(e -> { if (!rebuilding) select(tree.item()); });
    bind(tree, KeyEvent.VK_ENTER, "Preview Change", this::focusPreview);
    bind(tree, KeyEvent.VK_F5, "Refresh Changes", window.git::refresh);
    var toolbar = new JPanel(new BorderLayout());
    var title = new JBLabel("Local Changes");
    title.setBorder(JBUI.Borders.empty(3, 8));
    toolbar.add(title);
    toolbar.add(button(AllIcons.Actions.Refresh, "Refresh Changes (F5)", window.git::refresh), BorderLayout.LINE_END);
    add(toolbar, BorderLayout.NORTH);
    add(new JBScrollPane(tree));
    loadDelay.setRepeats(false);
    dirtyCheck = new Timer(150, e -> window.git.unsavedChanged());
    dirtyCheck.setRepeats(false);
    poll = new Timer(8000, e -> { if (window.frame.isActive() && window.git.backend() != null) window.git.refresh(); });
  }

  private final class ChangeTree extends Tree implements UiDataProvider {
    ChangeTree() { super(new DefaultTreeModel(new DefaultMutableTreeNode(""))); }
    @Nullable GitReview.Item item() {
      return getLastSelectedPathComponent() instanceof DefaultMutableTreeNode node && node.getUserObject() instanceof GitReview.Item row ? row : null;
    }
    @Override public void uiDataSnapshot(@NotNull DataSink sink) {
      var row = item();
      var file = row == null ? null : LocalFileSystem.getInstance().findFileByNioFile(row.path());
      sink.set(CommonDataKeys.PROJECT, window.project);
      if (row != null) sink.set(SELECTION, row);
      if (file != null) sink.set(CommonDataKeys.VIRTUAL_FILE, file); else sink.setNull(CommonDataKeys.VIRTUAL_FILE);
      sink.set(CommonDataKeys.VIRTUAL_FILE_ARRAY, file == null ? VirtualFile.EMPTY_ARRAY : new VirtualFile[]{file});
      sink.setNull(PlatformDataKeys.FILE_EDITOR);
      sink.setNull(CommonDataKeys.EDITOR);
    }
  }

  private static JButton button(Icon icon, String label, Runnable action) {
    var b = new JButton(icon);
    b.setFocusable(false);
    b.setToolTipText(label);
    b.getAccessibleContext().setAccessibleName(label);
    b.setBorder(JBUI.Borders.empty(3, 7));
    b.setContentAreaFilled(false);
    b.addActionListener(e -> action.run());
    return b;
  }

  private static void bind(JComponent component, int key, String name, Runnable action) {
    component.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(key, 0), name);
    component.getActionMap().put(name, new AbstractAction() {
      @Override public void actionPerformed(ActionEvent e) { action.run(); }
    });
  }

  void activate() {
    update();
    if (window.git.backend() != null) poll.start();
    window.git.refresh();
  }
  void focusList() { tree.requestFocusInWindow(); }
  void focusPreview() {
    select(tree.item());
    if (preview != null && preview.getPreferredFocusedComponent() != null) preview.getPreferredFocusedComponent().requestFocusInWindow();
  }
  @Nullable Path previewPath() { return selected == null ? null : selected.path(); }
  JComponent actionTarget() { return tree; }
  void documentChanged() { if (!dirtyCheck.isRunning()) dirtyCheck.start(); }
  void deactivate() {
    poll.stop();
    dirtyCheck.stop();
    dismiss();
    displayed = null;
    tree.setModel(new DefaultTreeModel(new DefaultMutableTreeNode("")));
  }

  void update() {
    var snapshot = window.git.snapshot();
    tree.getEmptyText().setText(snapshot == null ? window.git.detail() : "커밋되지 않은 변경 사항이 없습니다");
    if (Objects.equals(displayed, snapshot)) return;
    var groups = new EnumMap<GitReview.Group, DefaultMutableTreeNode>(GitReview.Group.class);
    var collapsed = EnumSet.noneOf(GitReview.Group.class);
    var old = (DefaultMutableTreeNode)tree.getModel().getRoot();
    for (int i = 0; i < old.getChildCount(); i++) {
      var node = (DefaultMutableTreeNode)old.getChildAt(i);
      if (!tree.isExpanded(new TreePath(node.getPath()))) collapsed.add((GitReview.Group)node.getUserObject());
    }
    var root = new DefaultMutableTreeNode("");
    TreePath restore = null;
    var previousRepo = displayed == null ? null : displayed.repository();
    displayed = snapshot;
    if (snapshot != null) for (var row : GitReview.items(snapshot)) {
      var parent = groups.computeIfAbsent(row.key().group(), g -> { var group = new DefaultMutableTreeNode(g); root.add(group); return group; });
      var child = new DefaultMutableTreeNode(row, false);
      parent.add(child);
      if (selected != null && selected.key().equals(row.key()) && snapshot.repository().equals(previousRepo)) restore = new TreePath(child.getPath());
    }
    rebuilding = true;
    try {
      tree.setModel(new DefaultTreeModel(root));
      groups.forEach((group, node) -> { if (!collapsed.contains(group)) tree.expandPath(new TreePath(node.getPath())); });
      if (restore != null) tree.setSelectionPath(restore);
    } finally { rebuilding = false; }
    select(tree.item());
  }

  void dismiss() { tree.clearSelection(); select(null); }
  boolean showingPreview() { return preview != null; }

  private void select(@Nullable GitReview.Item item) {
    if (Objects.equals(item, selected)) return;
    selected = item;
    loadDelay.stop();
    if (reading != null) { reading.cancel(); reading = null; }
    if (item == null) {
      if (previewLife != null) {
        window.preview(null);
        Disposer.dispose(previewLife);
        previewLife = null;
        preview = null;
      }
      return;
    }
    if (preview == null) {
      previewLife = Disposer.newDisposable("LightEdit changes preview");
      preview = DiffManager.getInstance().createRequestPanel(window.project, previewLife, window.frame);
      var view = new JPanel(new BorderLayout());
      var header = new JPanel(new BorderLayout());
      previewTitle.setBorder(JBUI.Borders.empty(3, 8));
      header.add(previewTitle);
      header.add(button(AllIcons.Actions.Close, "Close Preview (Esc)", this::dismiss), BorderLayout.LINE_END);
      view.add(header, BorderLayout.NORTH);
      view.add(preview.getComponent());
      bind(view, KeyEvent.VK_ESCAPE, "Close Preview", this::dismiss);
      window.preview(view);
    }
    String name = window.root.relativize(item.path()).toString();
    previewTitle.setText(item.key().group().title + "  ·  " + name);
    preview.setRequest(DiffRequestFactory.getInstance().createLoading(name));
    loadDelay.restart();
  }

  private void loadPreview() {
    var row = selected;
    if (displayed == null || row == null) return;
    Path repo = displayed.repository();
    var task = new EmptyProgressIndicator();
    reading = task;
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      try {
        ProgressManager.getInstance().runProcess(() -> {
          try {
            var data = GitReview.read(window.git.backend(), repo, row);
            if (task.isCanceled()) return;
            ApplicationManager.getApplication().invokeLater(() -> {
              if (reading != task || window.isClosed()) return;
              try { preview.setRequest(GitReview.request(window.project, repo, row, data)); }
              catch (ProcessCanceledException e) { throw e; }
              catch (java.io.IOException | RuntimeException e) { showError(e); }
            });
          } catch (ProcessCanceledException e) { throw e; }
          catch (java.io.IOException | com.intellij.openapi.vcs.VcsException | RuntimeException e) {
            ApplicationManager.getApplication().invokeLater(() -> { if (reading == task && !window.isClosed()) showError(e); });
          }
        }, task);
      } catch (ProcessCanceledException ignored) { /* Selection or window changed. */ }
    });
  }

  private void showError(Exception e) {
    preview.setRequest(new MessageDiffRequest("변경 내용을 읽을 수 없습니다. " + e.getLocalizedMessage()));
  }
}
