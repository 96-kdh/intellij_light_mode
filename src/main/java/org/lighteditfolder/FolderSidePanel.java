package org.lighteditfolder;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.*;
import com.intellij.ide.lightEdit.LightEditService;
import com.intellij.ide.lightEdit.LightEditorInfo;
import com.intellij.ide.lightEdit.LightEditorListener;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.ui.ColoredTreeCellRenderer;
import com.intellij.ui.DoubleClickListener;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.TreeSpeedSearch;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.lighteditfolder.FolderFiles.Entry;

import javax.swing.DropMode;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.TransferHandler;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.event.TreeExpansionEvent;
import javax.swing.event.TreeExpansionListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.BorderLayout;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseAdapter;
import java.awt.Rectangle;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The folder tree that stays on the left of the LightEdit window. Opening a file keeps the tree in place;
 * the tree follows whichever tab is selected. F5 reloads the selection from disk.
 */
final class FolderSidePanel extends JPanel {
  private static final Logger LOG = Logger.getInstance(FolderSidePanel.class);
  private static final Comparator<DefaultMutableTreeNode> DIRS_FIRST = Comparator
    .comparing((DefaultMutableTreeNode node) -> !entry(node).dir())
    .thenComparing(node -> entry(node).name(), String.CASE_INSENSITIVE_ORDER);

  private static final class LazyDirectory extends DefaultMutableTreeNode {
    boolean loaded;
    @Nullable List<Runnable> loading;
    LazyDirectory(Entry entry) { super(entry, true); }
  }

  private final Tree tree = new SelectionTree();
  private final JBLabel header = new JBLabel();
  private final Map<String, DefaultMutableTreeNode> fileNodes = new HashMap<>();
  private final Project project;
  private int request;
  private int revealRequest;
  private boolean initialized;
  private @Nullable Path root;
  private final @Nullable FolderWindow window;

  FolderSidePanel(@NotNull Project lightProject) {
    this(lightProject, null);
  }

  FolderSidePanel(@NotNull FolderWindow window) {
    this(window.project, window);
  }

  private FolderSidePanel(Project lightProject, @Nullable FolderWindow window) {
    super(new BorderLayout());
    this.window = window;
    this.project = lightProject;
    header.setBorder(JBUI.Borders.empty(4, 8));
    var heading = new JPanel(new BorderLayout());
    heading.add(header, BorderLayout.CENTER);
    var options = new JButton(AllIcons.Actions.More);
    options.setToolTipText("폴더 트리 옵션");
    options.getAccessibleContext().setAccessibleName(options.getToolTipText());
    options.setBorder(JBUI.Borders.empty(2, 6));
    options.setContentAreaFilled(false);
    options.addActionListener(e -> showOptions(options));
    heading.add(options, BorderLayout.EAST);
    add(heading, BorderLayout.NORTH);
    add(new JBScrollPane(tree), BorderLayout.CENTER);

    tree.setRootVisible(false);
    tree.setShowsRootHandles(true);
    tree.setCellRenderer(new ColoredTreeCellRenderer() {
      @Override
      public void customizeCellRenderer(@NotNull JTree t, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean focus) {
        Entry entry = entry((DefaultMutableTreeNode)value);
        setIcon(entry.dir() ? AllIcons.Nodes.Folder : FileTypeManager.getInstance().getFileTypeByFileName(entry.name()).getIcon());
        var color = selected || root == null ? null :
          entry.ignored() && FolderFeatures.options().gitStatus() ? FileStatus.IGNORED.getColor() :
          window == null ? null : window.git.color(root.resolve(entry.rel()));
        append(entry.name(), color == null ? SimpleTextAttributes.REGULAR_ATTRIBUTES : new SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, color));
      }
    });
    tree.addTreeExpansionListener(new TreeExpansionListener() {
      @Override public void treeExpanded(TreeExpansionEvent event) {
        var node = (DefaultMutableTreeNode)event.getPath().getLastPathComponent();
        if (root != null) trackInVfs(root.resolve(entry(node).rel()));
        if (node instanceof LazyDirectory dir) loadChildren(dir, null);
      }
      @Override public void treeCollapsed(TreeExpansionEvent event) {
        if (event.getPath().getLastPathComponent() instanceof LazyDirectory dir) forgetChildren(dir);
      }
    });
    tree.setDragEnabled(true);
    tree.setDropMode(DropMode.ON);
    tree.setTransferHandler(new FileDrop());
    // Keyboard copy/cut/paste stay with IDEA's keymap actions and TreeClipboard; the handler is only for drag and drop.
    for (String key : List.of("ctrl C", "ctrl X", "ctrl V", "ctrl INSERT", "shift INSERT", "shift DELETE", "COPY", "CUT", "PASTE"))
      tree.getInputMap(JComponent.WHEN_FOCUSED).put(javax.swing.KeyStroke.getKeyStroke(key), "none");
    TreeSpeedSearch.installOn(tree, true, path -> entry((DefaultMutableTreeNode)path.getLastPathComponent()).name());
    new DoubleClickListener() {
      @Override
      protected boolean onDoubleClick(@NotNull MouseEvent event) {
        if (!SwingUtilities.isLeftMouseButton(event)) return false;
        // The selection highlight spans the whole row, so a click anywhere on the row counts, not only on the label.
        TreePath clicked = rowAt(event.getX(), event.getY());
        if (clicked == null || entry((DefaultMutableTreeNode)clicked.getLastPathComponent()).dir()) return false;
        openPath(clicked);
        return true;
      }
    }.installOn(tree);
    tree.addMouseListener(new MouseAdapter() {
      @Override public void mousePressed(MouseEvent e) { popup(e); }
      @Override public void mouseReleased(MouseEvent e) { popup(e); }
      private void popup(MouseEvent e) {
        if (!e.isPopupTrigger()) return;
        TreePath path = rowAt(e.getX(), e.getY());
        if (path == null) tree.clearSelection();
        else if (!tree.isPathSelected(path)) tree.setSelectionPath(path);
        tree.requestFocusInWindow();
        popupMenu(e.getX(), e.getY());
        e.consume();
      }
    });
    tree.addKeyListener(new KeyAdapter() {
      private int popupKey;

      @Override
      public void keyPressed(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.VK_ENTER) {
          openPath(tree.getSelectionPath());
          event.consume();
        }
        else if (event.getKeyCode() == KeyEvent.VK_CONTEXT_MENU ||
            (event.getKeyCode() == KeyEvent.VK_F10 && event.getModifiersEx() == KeyEvent.SHIFT_DOWN_MASK)) {
          popupKey = event.getKeyCode();
          event.consume();
        } else if (event.getKeyCode() == KeyEvent.VK_F5 && event.getModifiersEx() == 0 && root != null) {
          new TreeFileActions(project, FolderSidePanel.this, window, root, selectedPaths()).reload();
          event.consume();
        }
      }

      @Override public void keyReleased(KeyEvent event) {
        if (popupKey == 0 || event.getKeyCode() != popupKey) return;
        popupKey = 0;
        event.consume();
        // On Windows the F10 release can dismiss a Swing popup opened during the key press.
        SwingUtilities.invokeLater(() -> {
          if (!tree.isFocusOwner()) return;
          TreePath path = tree.getSelectionPath();
          Rectangle b = path == null ? null : tree.getPathBounds(path);
          popupMenu(b == null ? 8 : b.x + 8, b == null ? 8 : b.y + b.height);
        });
      }
    });

    if (window == null) LightEditService.getInstance().getEditorManager().addListener(new LightEditorListener() {
      @Override
      public void afterSelect(@Nullable LightEditorInfo editorInfo) {
        if (editorInfo != null) reveal(editorInfo.getFile());
      }
    }, lightProject);
  }

  @Nullable Path getRoot() {
    return root;
  }

  void focusTree() {
    tree.requestFocusInWindow();
  }

  private void showOptions(JButton button) {
    Path folder = root;
    if (folder == null) return;
    var settings = LightFolderSettings.getInstance();
    var item = new JCheckBoxMenuItem("Git 무시 항목 표시", settings.showsIgnored(folder));
    item.addActionListener(e -> {
      if (!folder.equals(root)) return;
      settings.setShowIgnored(folder, item.isSelected());
      load(folder);
    });
    var menu = new JPopupMenu();
    menu.add(item);
    menu.show(button, button.getWidth() - menu.getPreferredSize().width, button.getHeight());
  }

  /** Lists {@code folder} off the UI thread, then swaps the tree in place. */
  void load(@NotNull Path folder) {
    load(folder, null);
  }

  void load(@NotNull Path folder, @Nullable Path select) {
    load(folder, select, null, null);
  }

  void load(@NotNull Path folder, @Nullable Path select, @Nullable Path old, @Nullable Path next) {
    int generation = ++request;
    Path priorRoot = root;
    if (!folder.equals(root) && old == null) initialized = false;
    root = folder;
    boolean includeIgnored = LightFolderSettings.getInstance().showsIgnored(folder);
    header.setText(String.valueOf(folder.getFileName()));
    header.setToolTipText(folder.toString());
    header.setForeground(SimpleTextAttributes.GRAYED_ATTRIBUTES.getFgColor());
    trackInVfs(folder);
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      FolderFiles.Listing listing = new FolderFiles.Listing(List.of(), List.of());
      try {
        // Everything Git keeps is loaded up front so that typing in the tree finds files in collapsed folders.
        listing = FolderFiles.listing(folder, true, includeIgnored);
      }
      catch (IOException e) {
        LOG.warn("Could not list " + folder, e);
      }
      var listed = listing;
      ApplicationManager.getApplication().invokeLater(() -> {
        if (generation == request && !project.isDisposed() && (window == null || !window.isClosed())) {
          show(folder, listed.files(), listed.ignored(), select, rel -> {
            if (old == null || next == null || priorRoot == null) return rel;
            Path moved = LightFolderSettings.moved(priorRoot.resolve(rel), old, next);
            return moved.startsWith(folder) ? folder.relativize(moved).toString().replace('\\', '/') : rel;
          });
        }
      }, ModalityState.any());
    });
  }

  private void show(Path folder, List<String> files, List<String> ignored, @Nullable Path select, java.util.function.UnaryOperator<String> remap) {
    List<String> expanded = new ArrayList<>();
    List<String> selected = new ArrayList<>();
    if (initialized) {
      var paths = tree.getExpandedDescendants(new TreePath(tree.getModel().getRoot()));
      if (paths != null) while (paths.hasMoreElements()) expanded.add(remap.apply(relative(paths.nextElement())));
      if (tree.getSelectionPaths() != null) for (TreePath path : tree.getSelectionPaths()) selected.add(remap.apply(relative(path)));
    }
    DefaultMutableTreeNode rootNode = new DefaultMutableTreeNode(new Entry(String.valueOf(folder.getFileName()), "", true));
    Map<String, DefaultMutableTreeNode> dirs = new HashMap<>();
    dirs.put("", rootNode);
    fileNodes.clear();
    for (String rel : files) {
      if (rel.endsWith("/")) {
        dir(dirs, rel.substring(0, rel.length() - 1));
        continue;
      }
      int slash = rel.lastIndexOf('/');
      DefaultMutableTreeNode node = new DefaultMutableTreeNode(new Entry(rel.substring(slash + 1), rel, false), false);
      dir(dirs, slash < 0 ? "" : rel.substring(0, slash)).add(node);
      fileNodes.put(rel, node);
    }
    // Ignored folders such as build/ or node_modules/ are read one level at a time when expanded.
    for (String entry : ignored) {
      boolean isDir = entry.endsWith("/");
      String rel = isDir ? entry.substring(0, entry.length() - 1) : entry;
      if (rel.isEmpty() || dirs.containsKey(rel) || fileNodes.containsKey(rel)) continue;
      int slash = rel.lastIndexOf('/');
      var item = new Entry(rel.substring(slash + 1), rel, isDir, true);
      var node = isDir ? new LazyDirectory(item) : new DefaultMutableTreeNode(item, false);
      dir(dirs, slash < 0 ? "" : rel.substring(0, slash)).add(node);
      fileNodes.put(rel, node);
    }
    sortChildren(rootNode);
    for (var node : dirs.values()) if (node != rootNode && node.getChildCount() == 0) node.setAllowsChildren(false);
    fileNodes.putAll(dirs);
    tree.setModel(new DefaultTreeModel(rootNode, true));
    header.setForeground(null);
    for (String rel : expanded) withNode(rel, node -> tree.expandPath(new TreePath(node.getPath())));
    if (select != null) reveal(select);
    else if (!initialized) reveal(window == null ? LightEditService.getInstance().getSelectedFile() : window.selectedFile());
    else {
      int selection = ++revealRequest;
      for (String rel : selected) withNode(rel, node -> {
        if (selection == revealRequest) tree.addSelectionPath(new TreePath(node.getPath()));
      });
    }
    initialized = true;
  }

  private void addChildren(DefaultMutableTreeNode parent, List<Entry> children) {
    for (Entry child : children) {
      var node = child.dir() ? new LazyDirectory(child) : new DefaultMutableTreeNode(child, false);
      parent.add(node);
      fileNodes.put(child.rel(), node);
    }
  }

  private void loadChildren(LazyDirectory dir, @Nullable Runnable afterLoad) {
    if (root == null || dir.loaded) return;
    if (dir.loading != null) {
      if (afterLoad != null) dir.loading.add(afterLoad);
      return;
    }
    var callbacks = new ArrayList<Runnable>();
    if (afterLoad != null) callbacks.add(afterLoad);
    dir.loading = callbacks;
    String rel = entry(dir).rel();
    Path folder = root;
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      List<Entry> children = null;
      try { children = FolderFiles.children(folder, rel); }
      catch (IOException e) { LOG.debug("Could not list " + folder.resolve(rel), e); }
      List<Entry> result = children;
      ApplicationManager.getApplication().invokeLater(() -> {
        if (dir.loading != callbacks || fileNodes.get(rel) != dir || !folder.equals(root) ||
            project.isDisposed() || (window != null && window.isClosed())) return;
        dir.loading = null;
        if (result == null) return; // Retry on the next expansion or refresh.
        dir.loaded = true;
        addChildren(dir, result);
        var model = (DefaultTreeModel)tree.getModel();
        if (result.isEmpty()) {
          dir.setAllowsChildren(false);
          model.nodeChanged(dir);
        } else {
          model.nodesWereInserted(dir, java.util.stream.IntStream.range(0, result.size()).toArray());
        }
        callbacks.forEach(Runnable::run);
      }, ModalityState.any());
    });
  }

  private void forgetChildren(LazyDirectory dir) {
    if (fileNodes.get(entry(dir).rel()) != dir) return;
    dir.loading = null; // A result for a collapsed branch must not repopulate it later.
    dir.loaded = false;
    var descendants = dir.depthFirstEnumeration();
    while (descendants.hasMoreElements()) {
      var node = (DefaultMutableTreeNode)descendants.nextElement();
      if (node != dir) fileNodes.remove(entry(node).rel(), node);
    }
    dir.removeAllChildren();
    ((DefaultTreeModel)tree.getModel()).nodeStructureChanged(dir);
  }

  /**
   * The VFS reports creations and deletions only inside directories it has listed. Listing the root and each expanded
   * directory lets the folder watcher keep the visible part of the tree current after changes from other programs.
   */
  private static void trackInVfs(Path directory) {
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory);
      if (file != null && file.isDirectory()) file.getChildren();
    });
  }

  /** Resolves a path for tab selection or refresh by loading just its missing ancestors. */
  private void withNode(String rel, Consumer<DefaultMutableTreeNode> action) {
    var node = fileNodes.get(rel);
    if (node != null) { action.accept(node); return; }
    for (int end = rel.lastIndexOf('/'); end >= 0; end = rel.lastIndexOf('/', end - 1)) {
      var parent = fileNodes.get(rel.substring(0, end));
      if (parent == null) continue;
      if (parent instanceof LazyDirectory dir && !dir.loaded) loadChildren(dir, () -> withNode(rel, action));
      return;
    }
  }

  private void openPath(@Nullable TreePath path) {
    if (path == null || root == null) return;
    Entry entry = entry((DefaultMutableTreeNode)path.getLastPathComponent());
    if (entry.dir()) {
      if (tree.isExpanded(path)) tree.collapsePath(path);
      else tree.expandPath(path);
      return;
    }
    if (window == null) LightFolder.open(root.resolve(entry.rel()), -1, 0);
    else {
      Path file = root.resolve(entry.rel());
      ApplicationManager.getApplication().invokeLater(() -> {
        if (isShowing()) window.open(file, -1, 0);
      });
    }
  }

  /** Selects {@code file} in the tree when it belongs to the current folder. */
  void reveal(@Nullable VirtualFile file) {
    if (file == null || root == null || !file.isInLocalFileSystem()) return;
    reveal(file.toNioPath());
  }

  private void reveal(Path path) {
    if (root == null || !path.startsWith(root)) return;
    int selection = ++revealRequest;
    withNode(root.relativize(path).toString().replace('\\', '/'), node -> {
      if (selection != revealRequest) return;
      TreePath treePath = new TreePath(node.getPath());
      tree.expandPath(treePath.getParentPath());
      tree.setSelectionPath(treePath);
      tree.scrollPathToVisible(treePath);
    });
  }

  /** The row under the point across the full tree width; {@code null} in the blank space below the last row. */
  private @Nullable TreePath rowAt(int x, int y) {
    TreePath path = tree.getClosestPathForLocation(x, y);
    Rectangle bounds = path == null ? null : tree.getPathBounds(path);
    if (bounds == null || y < bounds.y || y >= bounds.y + bounds.height) return null;
    return path;
  }

  private static String relative(TreePath path) { return entry((DefaultMutableTreeNode)path.getLastPathComponent()).rel(); }

  private List<Path> selectedPaths() {
    if (root == null) return List.of();
    TreePath[] selected = tree.getSelectionPaths();
    if (selected == null || selected.length == 0) return List.of(root);
    return java.util.Arrays.stream(selected).map(path -> root.resolve(relative(path))).toList();
  }

  /**
   * Dragging inside the tree moves (hold Ctrl to copy); files dropped from Explorer or another window are copied.
   * The drop is applied after the drag session ends so that its dialogs do not run inside the native drop.
   */
  private final class FileDrop extends TransferHandler {
    private @Nullable List<Path> dragging;

    @Override public int getSourceActions(JComponent c) { return COPY_OR_MOVE; }

    @Override protected @Nullable Transferable createTransferable(JComponent c) {
      if (root == null) return null;
      var paths = TreeDelete.topLevel(selectedPaths());
      if (paths.isEmpty() || paths.contains(root)) return null;
      dragging = paths;
      return new TreeClipboard.FileList(paths.stream().map(Path::toFile).toList());
    }

    @Override protected void exportDone(JComponent source, Transferable data, int action) { dragging = null; }

    @Override public boolean canImport(TransferSupport support) {
      if (!support.isDrop() || root == null || !support.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return false;
      if (dragging == null) support.setDropAction(COPY);
      return dropTarget(support) != null;
    }

    @Override public boolean importData(TransferSupport support) {
      if (!canImport(support)) return false;
      Path destination = dropTarget(support);
      List<Path> sources;
      try {
        @SuppressWarnings("unchecked") var files = (List<java.io.File>)support.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
        sources = files.stream().map(java.io.File::toPath).toList();
      } catch (UnsupportedFlavorException | IOException e) {
        return false;
      }
      boolean move = dragging != null && support.getDropAction() == MOVE;
      if (sources.isEmpty() || destination == null) return false;
      ApplicationManager.getApplication().invokeLater(() -> {
        if (!project.isDisposed() && isShowing()) TreeClipboard.transfer(project, FolderSidePanel.this, sources, destination, move);
      });
      return true;
    }

    private @Nullable Path dropTarget(TransferSupport support) {
      if (root == null) return null;
      var location = (JTree.DropLocation)support.getDropLocation();
      TreePath path = location.getPath();
      if (path == null) return root;
      Entry entry = entry((DefaultMutableTreeNode)path.getLastPathComponent());
      Path target = root.resolve(entry.rel());
      Path folder = entry.dir() ? target : target.getParent();
      // Dropping a dragged folder onto itself or its own subtree has no destination.
      if (dragging != null && support.getDropAction() == MOVE && dragging.stream().anyMatch(folder::startsWith)) return null;
      return folder;
    }
  }

  private final class SelectionTree extends Tree implements UiDataProvider {
    SelectionTree() { super(new DefaultTreeModel(new DefaultMutableTreeNode(new Entry("", "", true)))); }
    @Override public void uiDataSnapshot(@NotNull DataSink sink) {
      var fs = LocalFileSystem.getInstance();
      var paths = selectedPaths();
      var clipboard = new TreeClipboard(project, FolderSidePanel.this, paths);
      sink.set(PlatformDataKeys.COPY_PROVIDER, clipboard);
      sink.set(PlatformDataKeys.PASTE_PROVIDER, clipboard);
      sink.set(PlatformDataKeys.CUT_PROVIDER, clipboard);
      if (root != null) sink.set(PlatformDataKeys.DELETE_ELEMENT_PROVIDER, new TreeDelete(project, FolderSidePanel.this, window, root, paths));
      VirtualFile[] files = paths.stream().map(fs::findFileByNioFile).filter(java.util.Objects::nonNull).toArray(VirtualFile[]::new);
      sink.set(CommonDataKeys.PROJECT, project);
      sink.set(CommonDataKeys.VIRTUAL_FILE_ARRAY, files);
      if (files.length > 0) sink.set(CommonDataKeys.VIRTUAL_FILE, files[0]); else sink.setNull(CommonDataKeys.VIRTUAL_FILE);
      sink.setNull(CommonDataKeys.EDITOR);
      sink.setNull(PlatformDataKeys.FILE_EDITOR);
    }
  }

  private void popupMenu(int x, int y) {
    if (root == null) return;
    var selection = new TreeFileActions(project, this, window, root, selectedPaths());
    var context = selection.context(tree);
    var popup = ActionManager.getInstance().createActionPopupMenu("LightFolder.TreePopup", selection.group());
    popup.setDataContext(() -> context);
    popup.getComponent().show(tree, x, y);
  }

  private static DefaultMutableTreeNode dir(Map<String, DefaultMutableTreeNode> dirs, String rel) {
    DefaultMutableTreeNode existing = dirs.get(rel);
    if (existing != null) return existing;
    int slash = rel.lastIndexOf('/');
    DefaultMutableTreeNode node = new DefaultMutableTreeNode(new Entry(rel.substring(slash + 1), rel, true));
    dir(dirs, slash < 0 ? "" : rel.substring(0, slash)).add(node);
    dirs.put(rel, node);
    return node;
  }

  private static void sortChildren(DefaultMutableTreeNode node) {
    if (node.getChildCount() == 0) return;
    List<DefaultMutableTreeNode> children = new ArrayList<>();
    for (int i = 0; i < node.getChildCount(); i++) children.add((DefaultMutableTreeNode)node.getChildAt(i));
    children.sort(DIRS_FIRST);
    node.removeAllChildren();
    for (DefaultMutableTreeNode child : children) {
      node.add(child);
      sortChildren(child);
    }
  }

  private static Entry entry(DefaultMutableTreeNode node) {
    return (Entry)node.getUserObject();
  }
}
