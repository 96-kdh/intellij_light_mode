package org.lighteditfolder;

import com.intellij.icons.AllIcons;
import com.intellij.ide.DataManager;
import com.intellij.ide.actions.CloseAction;
import com.intellij.ide.lightEdit.*;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.keymap.KeymapUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.tabs.TabInfo;
import com.intellij.ui.tabs.TabsListener;
import com.intellij.ui.tabs.impl.JBEditorTabs;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** One folder owns its tree, tab selection and disposable editors. All folders share the same LightEdit project. */
final class FolderWindow {
  private static final List<String> FOLDER_SEARCH_ACTIONS = List.of("LightFolder.FindInFolder", "LightFolder.ReplaceInFolder");
  final Project project;
  Path root;
  final FolderFrame frame;
  final FolderGit git;
  final JPanel panel = new JPanel(new BorderLayout());
  private final FolderWindows owner;
  private final Disposable lifetime = Disposer.newDisposable("LightEdit folder window");
  private final LightEditorManagerImpl manager;
  private final JBEditorTabs tabs;
  private final FolderSidePanel side;
  private final GitChangesPanel changes;
  private final JBTabbedPane sidebar = new JBTabbedPane();
  private final JPanel editorArea = new JPanel(new CardLayout());
  private JComponent previewComponent;
  private final Timer treeRefresh;
  private @Nullable LocalFileSystem.WatchRequest watch;
  private final LinkedHashMap<VirtualFile, TabInfo> open = new LinkedHashMap<>();
  private final List<String> recentFiles = new ArrayList<>();
  private final java.util.Map<TabInfo, Disposable> tabLifetimes = new java.util.HashMap<>();
  private final WindowAdapter frameListener;
  private final ComponentAdapter geometryListener;
  private final JLabel status = new JLabel();
  private final JLabel language = new JLabel();
  private final JButton copyAbsolute = new JButton(), copyRelative = new JButton();
  private final JButton branch = new JButton();
  private Rectangle normalBounds;
  private boolean restoring = true;
  private boolean closed;
  private boolean selecting;
  private boolean sidebarWanted = true;
  private boolean changesWanted;
  private boolean changingFeatures;

  FolderWindow(FolderWindows owner, Project project, Path root) {
    this.owner = owner;
    this.project = project;
    this.root = root;
    frame = new FolderFrame();
    var service = LightEditService.getInstance();
    manager = new LightEditorManagerImpl((LightEditServiceImpl)service);
    Disposer.register(lifetime, manager);
    for (String id : FOLDER_SEARCH_ACTIONS) ActionManager.getInstance().getAction(id).registerCustomShortcutSet(panel, lifetime);
    git = new FolderGit(this);
    tabs = new JBEditorTabs(project, lifetime);
    side = new FolderSidePanel(this);
    changes = new GitChangesPanel(this);
    sidebar.addChangeListener(e -> sidebarChanged());
    editorArea.add(tabs, "editor");
    treeRefresh = new Timer(350, e -> side.load(this.root));
    treeRefresh.setRepeats(false);
    watchRoot();
    var splitter = new OnePixelSplitter(false, "LightFolder.Splitter", 0.22f);
    splitter.setFirstComponent(sidebar);
    splitter.setSecondComponent(editorArea);
    panel.add(splitter, BorderLayout.CENTER);
    frame.setEditorMenu(FolderMenus.create(this));
    frame.setContentPane(panel);
    var footer = new JPanel(new BorderLayout());
    footer.setBorder(JBUI.Borders.customLineTop(JBUI.CurrentTheme.CustomFrameDecorations.separatorForeground()));
    status.setBorder(JBUI.Borders.empty(2, 8));
    // The path label may shrink in a narrow window; the copy buttons stay right after it.
    status.setMinimumSize(new Dimension(0, 0));
    var location = new JPanel();
    location.setLayout(new BoxLayout(location, BoxLayout.X_AXIS));
    location.add(status);
    location.add(pathButton(copyAbsolute, "Copy Absolute Path", "현재 파일의 절대 경로를 복사합니다", false));
    location.add(pathButton(copyRelative, "Copy Path from Root", "현재 파일의 경로를 폴더 루트 기준으로 복사합니다", true));
    location.add(Box.createHorizontalGlue());
    footer.add(location, BorderLayout.CENTER);
    var autosave = new JButton();
    autosave.setFocusable(false);
    autosave.setContentAreaFilled(false);
    autosave.setBorder(JBUI.Borders.empty(2, 8));
    autosave.setText(autosaveText(service.isAutosaveMode()));
    autosave.addActionListener(e -> service.setAutosaveMode(!service.isAutosaveMode()));
    service.getEditorManager().addListener(new LightEditorListener() {
      @Override public void autosaveModeChanged(boolean enabled) { autosave.setText(autosaveText(enabled)); }
    }, lifetime);
    branch.setFocusable(false);
    branch.setBorder(JBUI.Borders.empty(2, 8));
    branch.setContentAreaFilled(false);
    branch.setText(git.label());
    branch.setToolTipText(git.detail());
    branch.addActionListener(e -> {
      var popup = ActionManager.getInstance().createActionPopupMenu("LightFolder.Git", FolderIdeMenus.git(this));
      popup.setTargetComponent(actionTarget());
      popup.getComponent().show(branch, 0, branch.getHeight());
    });
    var indicators = new JPanel(new FlowLayout(FlowLayout.TRAILING, 0, 0));
    language.setBorder(JBUI.Borders.empty(2, 8));
    indicators.add(language);
    indicators.add(branch);
    indicators.add(autosave);
    footer.add(indicators, BorderLayout.LINE_END);
    panel.add(footer, BorderLayout.SOUTH);
    DataManager.registerDataProvider(panel, id -> {
      if (CommonDataKeys.PROJECT.is(id)) return project;
      if (CloseAction.CloseTarget.KEY.is(id)) return (CloseAction.CloseTarget)this::closeSelected;
      if (changes.showingPreview()) return null;
      if (CommonDataKeys.VIRTUAL_FILE.is(id)) return selectedFile();
      if (CommonDataKeys.VIRTUAL_FILE_ARRAY.is(id)) return selectedFile() == null ? VirtualFile.EMPTY_ARRAY : new VirtualFile[]{selectedFile()};
      if (PlatformDataKeys.FILE_EDITOR.is(id)) return selectedEditor();
      if (CommonDataKeys.EDITOR.is(id)) return editor();
      return null;
    });
    frameListener = new WindowAdapter() {
      @Override public void windowActivated(WindowEvent e) { owner.activated(FolderWindow.this); }
      @Override public void windowClosing(WindowEvent e) { owner.close(FolderWindow.this); }
    };
    frame.addWindowListener(frameListener);
    geometryListener = new ComponentAdapter() {
      @Override public void componentResized(ComponentEvent e) { geometryChanged(); }
      @Override public void componentMoved(ComponentEvent e) { geometryChanged(); }
    };
    frame.addComponentListener(geometryListener);
    tabs.addListener(new TabsListener() {
      @Override public void selectionChanged(TabInfo before, TabInfo after) {
        if (closed) return;
        if (before != null && info(before).getFileEditor().isValid()) info(before).getFileEditor().deselectNotify();
        if (after != null) info(after).getFileEditor().selectNotify();
        FolderWindow.this.selectionChanged();
      }
    }, lifetime);
  }

  private static String autosaveText(boolean enabled) { return enabled ? "Autosave: on" : "Autosave: off"; }

  void show(LightFolderSettings.FolderSession state, int offset) {
    if (state.width >= 240 && state.height >= 180) {
      Rectangle saved = new Rectangle(state.x, state.y, state.width, state.height);
      if (java.util.Arrays.stream(GraphicsEnvironment.getLocalGraphicsEnvironment().getScreenDevices())
          .anyMatch(device -> device.getDefaultConfiguration().getBounds().intersects(saved))) {
        frame.setExtendedState(Frame.NORMAL);
        frame.setBounds(saved);
        normalBounds = saved;
        if (state.maximized) frame.setExtendedState(Frame.MAXIMIZED_BOTH);
      }
    }
    if (normalBounds == null) {
      Rectangle area = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
      frame.setSize(Math.min(area.width, 1120), Math.min(area.height, 820));
      frame.setLocation(area.x + 24 * (offset % 5), area.y + 24 * (offset % 5));
    }
    sidebarWanted = state.tree;
    changesWanted = state.changes;
    applyFeatures();
    recentFiles.addAll(state.recentFiles);
    frame.setVisible(true);
    WindowsIdentity.applyTo(frame);
    VirtualFile active = null;
    for (String raw : state.files) {
      try {
        var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(raw));
        if (file == null || file.isDirectory()) continue;
        open(file, false);
        if (raw.equals(state.selected)) active = file;
      } catch (InvalidPathException ignored) { }
    }
    if (active != null && open.containsKey(active)) tabs.select(open.get(active), false);
    restoring = false;
    if (changesVisible()) changes.activate();
    selectionChanged();
  }

  void activate() {
    if ((frame.getExtendedState() & Frame.ICONIFIED) != 0) frame.setExtendedState(frame.getExtendedState() & ~Frame.ICONIFIED);
    frame.setVisible(true);
    frame.toFront();
    frame.requestFocus();
    owner.activated(this);
  }

  private static LightEditorInfo info(TabInfo t) { return (LightEditorInfo)t.getObject(); }
  private @Nullable LightEditorInfo selected() {
    TabInfo t = tabs.getSelectedInfo();
    return t == null ? null : info(t);
  }
  @Nullable VirtualFile selectedFile() { var i = selected(); return i == null ? null : i.getFile(); }
  @Nullable FileEditor selectedEditor() { var i = selected(); return i == null ? null : i.getFileEditor(); }
  private @Nullable Editor editor() { return selectedEditor() instanceof TextEditor text ? text.getEditor() : null; }
  boolean hasFile(VirtualFile file) { return open.containsKey(file); }
  boolean isClosed() { return closed; }
  boolean changesVisible() { return sidebar.isVisible() && sidebar.getSelectedComponent() == changes; }

  Set<Path> unsavedPaths() {
    var paths = new java.util.HashSet<Path>();
    var manager = FileDocumentManager.getInstance();
    for (var document : manager.getUnsavedDocuments()) {
      var file = manager.getFile(document);
      if (file != null && file.isValid() && file.isInLocalFileSystem() && file.toNioPath().startsWith(root)) paths.add(file.toNioPath());
    }
    return Set.copyOf(paths);
  }

  void preview(@Nullable JComponent component) {
    if (previewComponent != null) editorArea.remove(previewComponent);
    previewComponent = component;
    language.setVisible(component == null && selectedFile() != null);
    if (component != null) editorArea.add(component, "preview");
    ((CardLayout)editorArea.getLayout()).show(editorArea, component == null ? "editor" : "preview");
    editorArea.revalidate();
    editorArea.repaint();
  }
  void refreshTreeSoon() { if (!closed && FolderFeatures.options().tree()) treeRefresh.restart(); }

  void applyFeatures() {
    var options = FolderFeatures.options();
    changingFeatures = true;
    try {
      if (options.tree() && sidebar.indexOfComponent(side) < 0) {
        sidebar.insertTab("Project", null, side, null, 0);
        side.load(root);
      } else if (!options.tree()) {
        treeRefresh.stop();
        sidebar.remove(side);
      }
      if (options.changes() && sidebar.indexOfComponent(changes) < 0) sidebar.addTab("Changes", changes);
      if (!options.changes()) sidebar.remove(changes);
      if (sidebar.getTabCount() > 0) {
        sidebar.setSelectedComponent(options.changes() && (changesWanted || !options.tree()) ? changes : side);
      }
      sidebar.setVisible(sidebarWanted && sidebar.getTabCount() > 0);
    } finally { changingFeatures = false; }
    branch.setVisible(options.gitStatus());
    if (changesVisible()) changes.activate(); else changes.deactivate();
    git.featuresChanged();
    updateGit();
    panel.revalidate();
    panel.repaint();
  }
  /** Closes tabs whose file is gone, without a save prompt: the file no longer exists to save to. */
  void filesDeleted(Path gone) {
    if (closed) return;
    boolean closedAny = false;
    for (var file : List.copyOf(open.keySet())) {
      if (file.isValid() && !file.toNioPath().startsWith(gone)) continue;
      closedAny = true;
      TabInfo t = open.remove(file);
      tabs.removeTab(t);
      Disposer.dispose(tabLifetimes.remove(t));
      manager.closeEditor(info(t));
      recentFiles.remove(file.getPath().replace('/', java.io.File.separatorChar));
    }
    if (closedAny) selectionChanged();
  }

  /** Lets the native file watcher report outside changes under this folder to the VFS listener. */
  private void watchRoot() {
    var fs = LocalFileSystem.getInstance();
    if (watch != null) fs.removeWatchedRoot(watch);
    watch = closed ? null : fs.addRootToWatch(root.toString(), true);
  }

  boolean followsMove(Path old, Path next) {
    return old.startsWith(root) || next.startsWith(root) || root.startsWith(old) ||
      open.keySet().stream().anyMatch(file -> file.toNioPath().startsWith(next));
  }

  void updateGit() {
    branch.setText(git.label());
    branch.setToolTipText(git.detail());
    for (var entry : open.entrySet()) decorate(entry.getKey(), entry.getValue());
    side.repaint();
    var snapshot = git.snapshot();
    int index = sidebar.indexOfComponent(changes);
    if (index >= 0) sidebar.setTitleAt(index, snapshot == null ? "Changes" : "Changes (" + snapshot.changes().size() + ")");
    if (changesVisible()) changes.update();
  }

  private void decorate(VirtualFile file, TabInfo tab) {
    String state = git.status(file.toNioPath());
    tab.setDefaultForeground(git.color(file.toNioPath()));
    tab.setTooltipText(state == null ? file.getPresentableUrl() : file.getPresentableUrl() + "  ·  " + state);
  }

  void open(Path path, int line, int column) {
    var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
    if (file == null || file.isDirectory()) return;
    open(file, true);
    Editor editor = editor();
    if (line >= 0 && file.equals(selectedFile()) && editor != null) {
      editor.getCaretModel().moveToLogicalPosition(new LogicalPosition(line, column));
      editor.getScrollingModel().scrollToCaret(ScrollType.CENTER);
    }
  }

  void open(VirtualFile file, boolean focus) {
    if (changes.showingPreview()) changes.dismiss();
    TabInfo tab = open.get(file);
    if (tab == null) {
      var item = manager.createEditor(file);
      if (item == null) {
        if (!restoring) Messages.showInfoMessage(panel, file.getPresentableUrl(), "이 파일을 편집할 수 없습니다");
        return;
      }
      var ed = item.getFileEditor();
      tab = new TabInfo(ed.getComponent()).setObject(item).setText(file.getName()).setIcon(FolderFileTypes.icon(file))
        .setTooltipText(file.getPresentableUrl()).setPreferredFocusableComponent(ed.getPreferredFocusedComponent());
      var close = new LightFolderAction(true) {
        @Override public void actionPerformed(@NotNull AnActionEvent e) { closeTab(file); }
        @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
        @Override public void update(@NotNull AnActionEvent e) {
          e.getPresentation().setEnabledAndVisible(true);
          e.getPresentation().setIcon(item.isSaveRequired() ? AllIcons.General.Modified : AllIcons.Actions.Close);
          e.getPresentation().setHoveredIcon(AllIcons.Actions.CloseHovered);
        }
      };
      close.getTemplatePresentation().setText("Close Tab");
      tab.setTabLabelActions(new DefaultActionGroup(close), ActionPlaces.EDITOR_TAB);
      open.put(file, tab);
      decorate(file, tab);
      var life = Disposer.newDisposable(lifetime, "LightEdit file tab");
      tabLifetimes.put(tab, life);
      FolderFileTypes.watchHighlighter(file, ed, life);
      var doc = FileDocumentManager.getInstance().getDocument(file);
      if (doc != null) doc.addDocumentListener(new DocumentListener() {
        @Override public void documentChanged(@NotNull DocumentEvent e) {
          tabs.repaint();
          if (changesVisible()) changes.documentChanged();
        }
      }, life);
      tabs.addTab(tab);
    }
    tabs.select(tab, focus);
    selectionChanged();
  }

  List<Path> recentFiles() {
    var listed = new ArrayList<Path>();
    for (String name : recentFiles) {
      Path path = Path.of(name);
      if (Files.isRegularFile(path) && open.keySet().stream().noneMatch(f -> f.toNioPath().equals(path))) listed.add(path);
    }
    return listed;
  }

  void openInProject() {
    Path path = changes.previewPath();
    var file = path == null ? selectedFile() : LocalFileSystem.getInstance().findFileByNioFile(path);
    if (file != null) com.intellij.ide.lightEdit.intentions.openInProject.LightEditOpenInProjectIntention.performOn(project, file);
  }

  /** The file shown in the status bar, or the folder root when no tab is selected. */
  private @Nullable Path statusPath() {
    VirtualFile selected = selectedFile();
    if (selected == null) return root;
    return selected.isInLocalFileSystem() ? selected.toNioPath() : null;
  }

  private JButton pathButton(JButton button, String text, String tooltip, boolean fromRoot) {
    button.setText(text);
    button.setIcon(AllIcons.Actions.Copy);
    button.setToolTipText(tooltip);
    button.getAccessibleContext().setAccessibleName(text);
    button.setFocusable(false);
    button.setContentAreaFilled(false);
    button.setBorder(JBUI.Borders.empty(2, 6));
    var restore = new Timer(1500, e -> button.setText(text));
    restore.setRepeats(false);
    button.addActionListener(e -> {
      Path path = statusPath();
      if (path == null || (fromRoot && !path.startsWith(root))) return;
      String value = !fromRoot ? path.toString() : path.equals(root) ? "." : root.relativize(path).toString();
      com.intellij.openapi.ide.CopyPasteManager.getInstance().setContents(new java.awt.datatransfer.StringSelection(value));
      button.setText("Copied");
      restore.restart();
    });
    return button;
  }

  private void selectionChanged() {
    if (closed || selecting) return;
    selecting = true;
    try {
      VirtualFile selected = selectedFile();
      String name = root.getFileName() == null ? root.toString() : root.getFileName().toString();
      frame.setTitle(selected == null ? name + " — LightEdit" : selected.getName() + " — " + name + " — LightEdit");
      String path = selected == null ? root.toString() : selected.getPresentableUrl();
      status.setText("LightEdit mode     " + path);
      status.setToolTipText(path);
      language.setText(selected == null ? "" : FolderFileTypes.language(selected));
      language.setVisible(selected != null && previewComponent == null);
      Path current = statusPath();
      copyAbsolute.setEnabled(current != null);
      copyRelative.setEnabled(current != null && current.startsWith(root));
      if (FolderFeatures.options().tree()) side.reveal(selected);
      remember();
    } finally { selecting = false; }
  }

  void toggleTree() {
    showSidebar(side, true);
  }
  void showChanges() { showSidebar(changes, false); }
  void focusChangeDiff() { changes.focusPreview(); }

  private void showSidebar(JComponent target, boolean toggle) {
    if (sidebar.indexOfComponent(target) < 0) return;
    boolean same = sidebar.getSelectedComponent() == target;
    sidebarWanted = !(same && toggle && sidebar.isVisible());
    sidebar.setVisible(sidebarWanted);
    if (!same) sidebar.setSelectedComponent(target);
    else sidebarChanged();
    if (sidebar.isVisible()) {
      if (target == side) side.focusTree(); else changes.focusList();
    }
  }

  private void sidebarChanged() {
    if (restoring || closed || changingFeatures) return;
    changesWanted = sidebar.getSelectedComponent() == changes;
    if (changesVisible()) changes.activate(); else changes.deactivate();
    panel.revalidate();
    remember();
  }

  void choose() {
    var descriptor = new FileChooserDescriptor(true, true, false, false, false, true);
    descriptor.setTitle("LightEdit — 파일 또는 폴더 열기");
    var initial = LocalFileSystem.getInstance().findFileByNioFile(root);
    FileChooser.chooseFiles(descriptor, project, panel, initial, files -> {
      for (var file : files) {
        if (file.isDirectory()) owner.open(file.toNioPath());
        else open(file, true);
      }
    });
  }

  void saveSelected() { if (!changes.showingPreview() && selectedFile() != null) save(selectedFile()); }
  private boolean save(VirtualFile file) {
    var fdm = FileDocumentManager.getInstance();
    Document doc = fdm.getCachedDocument(file);
    if (doc != null && fdm.isDocumentUnsaved(doc)) {
      fdm.saveDocument(doc);
      if (fdm.isDocumentUnsaved(doc)) {
        Messages.showErrorDialog(panel, file.getPresentableUrl(), "변경 내용을 저장할 수 없습니다");
        return false;
      }
      git.refresh();
    }
    tabs.repaint();
    return true;
  }

  void filesChanged(@Nullable Path previous, Path next, boolean origin) {
    boolean affected = next.startsWith(root) || (previous != null && (previous.startsWith(root) || root.startsWith(previous)));
    if (previous != null) {
      boolean retitled = root.startsWith(previous);
      Path before = root;
      root = LightFolderSettings.moved(root, previous, next);
      if (!root.equals(before)) watchRoot();
      for (int i = 0; i < recentFiles.size(); i++) {
        recentFiles.set(i, LightFolderSettings.moved(Path.of(recentFiles.get(i)), previous, next).toString());
      }
      for (var entry : open.entrySet()) {
        var file = entry.getKey();
        if (!file.toNioPath().startsWith(next)) continue;
        retitled = true;
        entry.getValue().setText(file.getName()).setIcon(FolderFileTypes.icon(file));
        decorate(file, entry.getValue());
      }
      if (retitled) selectionChanged();
    }
    if (affected) {
      side.load(root, origin ? next : null, previous, next);
      git.refresh();
    }
  }

  void newOrSaveAs(boolean copy) {
    if (copy && changes.showingPreview()) return;
    VirtualFile source = selectedFile();
    if (copy && source == null) return;
    var chooser = new JFileChooser(root.toFile());
    chooser.setDialogTitle(copy ? "Save As…" : "New File…");
    if (copy) chooser.setSelectedFile(source.toNioPath().toFile());
    if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) return;
    Path target = chooser.getSelectedFile().toPath();
    try {
      if (!Files.exists(target)) Files.createFile(target);
      else if (!copy) { open(target, -1, 0); return; }
      else if (!target.equals(source.toNioPath()) && Messages.showYesNoDialog(panel, target.toString(), "기존 파일을 덮어쓸까요?", null) != Messages.YES) return;
      var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(target);
      if (file == null) throw new IOException(target.toString());
      if (copy && !file.equals(source)) {
        var fdm = FileDocumentManager.getInstance();
        Document from = fdm.getDocument(source), to = fdm.getDocument(file);
        if (from == null || to == null) throw new IOException(target.toString());
        WriteAction.run(() -> to.setText(from.getImmutableCharSequence()));
        if (!save(file)) return;
      } else if (copy) save(source);
      open(file, true);
      side.load(root);
    } catch (IOException e) { Messages.showErrorDialog(panel, e.toString(), "LightEdit"); }
  }

  void closeSelected() {
    if (changes.showingPreview()) changes.dismiss();
    else if (selectedFile() != null) closeTab(selectedFile());
  }

  private void closeTab(VirtualFile file) {
    TabInfo t = open.get(file);
    if (t == null || !confirm(List.of(file), false)) return;
    open.remove(file);
    String path = file.toNioPath().toString();
    recentFiles.remove(path);
    recentFiles.addFirst(path);
    if (recentFiles.size() > 30) recentFiles.removeLast();
    tabs.removeTab(t);
    Disposer.dispose(tabLifetimes.remove(t));
    manager.closeEditor(info(t));
    preserveOtherView(file);
    selectionChanged();
  }

  private void preserveOtherView(VirtualFile file) {
    // 252's manager clears its shared Document flag when any one editor closes.
    if (!owner.otherView(this, file)) return;
    Document doc = FileDocumentManager.getInstance().getCachedDocument(file);
    @SuppressWarnings("unchecked") Key<Boolean> flag = (Key<Boolean>)Key.findKeyByName("light.edit.no.implicit.save");
    if (doc != null && flag != null) doc.putUserData(flag, true);
  }

  boolean confirmClose(boolean wholeApp) { return confirm(new ArrayList<>(open.keySet()), wholeApp); }
  private boolean confirm(List<VirtualFile> files, boolean wholeApp) {
    var docs = FileDocumentManager.getInstance();
    var dirty = files.stream().filter(docs::isFileModified)
      .filter(file -> wholeApp || !owner.otherView(this, file)).toList();
    if (dirty.isEmpty()) return true;
    int answer = LightEditService.getInstance().isAutosaveMode() ? Messages.YES :
      Messages.showYesNoCancelDialog(panel, String.join("\n", dirty.stream().map(VirtualFile::getPresentableUrl).toList()),
        "변경 내용을 저장할까요?", "저장", "저장하지 않음", "취소", Messages.getQuestionIcon());
    if (answer == Messages.CANCEL || answer == -1) return false;
    for (VirtualFile file : dirty) {
      if (answer == Messages.YES) { if (!save(file)) return false; }
      else {
        Document doc = docs.getCachedDocument(file);
        if (doc != null) docs.reloadFromDisk(doc);
      }
    }
    return true;
  }

  private void geometryChanged() {
    if (!restoring && !closed && frame.isShowing() && frame.getExtendedState() == Frame.NORMAL) {
      normalBounds = frame.getBounds();
      remember();
    }
  }

  void remember() {
    if (restoring || closed) return;
    var state = new LightFolderSettings.FolderSession();
    state.folder = root.toString();
    state.recentFiles.addAll(recentFiles);
    state.files.addAll(tabs.getTabs().stream().map(t -> info(t).getFile().toNioPath().toString()).toList());
    var current = selectedFile();
    if (current != null) state.selected = current.toNioPath().toString();
    state.tree = sidebarWanted;
    state.changes = changesWanted;
    Rectangle b = normalBounds != null ? normalBounds : frame.getBounds();
    state.x = b.x; state.y = b.y; state.width = b.width; state.height = b.height;
    state.maximized = (frame.getExtendedState() & Frame.MAXIMIZED_BOTH) == Frame.MAXIMIZED_BOTH;
    LightFolderSettings.getInstance().put(state);
  }

  void runAction(String id) {
    if (!FolderFeatures.options().allows(id)) return;
    AnAction action = ActionManager.getInstance().getAction(id);
    if (action == null) return;
    ActionManager.getInstance().tryToExecute(action, null, actionTarget(), ActionPlaces.MAIN_MENU, true);
  }

  JComponent actionTarget() {
    var focus = frame.getMostRecentFocusOwner();
    if (focus instanceof JComponent component && component.isShowing() && SwingUtilities.isDescendingFrom(component, panel) && component != branch) return component;
    if (changesVisible()) return changes.actionTarget();
    var preferred = selectedEditor() == null ? null : selectedEditor().getPreferredFocusedComponent();
    return preferred == null ? panel : preferred;
  }

  boolean shortcut(KeyEvent k) {
    int mods = k.getModifiersEx(), code = k.getKeyCode();
    boolean redo = KeymapUtil.isEventForAction(k, "$Redo");
    if ((redo || KeymapUtil.isEventForAction(k, "$Undo")) && FolderFeatures.options().allows(redo ? "$Redo" : "$Undo")) {
      var fileEditor = selectedEditor();
      if (fileEditor != null && !changes.showingPreview() && SwingUtilities.isDescendingFrom(k.getComponent(), fileEditor.getComponent())) {
        // Undo targets the selected FileEditor in this window within the shared project.
        var history = UndoManager.getInstance(project);
        ApplicationManager.getApplication().invokeLater(() -> {
          if (closed || !fileEditor.isValid() || fileEditor != selectedEditor()) return;
          if (redo && history.isRedoAvailable(fileEditor)) history.redo(fileEditor);
          if (!redo && history.isUndoAvailable(fileEditor)) history.undo(fileEditor);
        }, ModalityState.nonModal(), project.getDisposed());
        return true;
      }
    }
    for (String id : FOLDER_SEARCH_ACTIONS) {
      if (KeymapUtil.isEventForAction(k, id) && FolderFeatures.options().allows(id)) {
        runAction(id);
        return true;
      }
    }
    if (mods == InputEvent.CTRL_DOWN_MASK) {
      switch (code) {
        case KeyEvent.VK_S -> { if (FolderFeatures.options().allows("SaveAll")) saveSelected(); }
        case KeyEvent.VK_O -> { if (FolderFeatures.options().allows("OpenFile")) choose(); }
        case KeyEvent.VK_W, KeyEvent.VK_F4 -> { if (FolderFeatures.options().allows("CloseContent")) closeSelected(); }
        case KeyEvent.VK_PAGE_UP, KeyEvent.VK_PAGE_DOWN -> {
          if (!FolderFeatures.options().allows(code == KeyEvent.VK_PAGE_DOWN ? "NextTab" : "PreviousTab")) return true;
          if (changes.showingPreview()) changes.dismiss();
          int n = tabs.getTabCount();
          if (n > 1) tabs.select(tabs.getTabAt(Math.floorMod(tabs.getIndexOf(tabs.getSelectedInfo()) + (code == KeyEvent.VK_PAGE_DOWN ? 1 : -1), n)), true);
        }
        default -> { return false; }
      }
      return true;
    }
    if (mods == InputEvent.ALT_DOWN_MASK && code == KeyEvent.VK_1 && FolderFeatures.options().tree()) { toggleTree(); return true; }
    if (mods == InputEvent.ALT_DOWN_MASK && code == KeyEvent.VK_0 && FolderFeatures.options().changes()) { showSidebar(changes, true); return true; }
    if (mods == 0 && code == KeyEvent.VK_ESCAPE && changes.showingPreview()
        && !(k.getComponent() instanceof javax.swing.text.JTextComponent)) {
      changes.dismiss(); changes.focusList(); return true;
    }
    if (mods == (InputEvent.CTRL_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK)) {
      if (code == KeyEvent.VK_N) {
        String id = "LightFolder.GotoFile";
        if (!FolderFeatures.options().allows(id)) return false;
        runAction(id);
        return true;
      }
      if (code == KeyEvent.VK_S) { newOrSaveAs(true); return true; }
    }
    return false;
  }

  void release() {
    if (closed) return;
    closed = true;
    git.dispose();
    changes.deactivate();
    treeRefresh.stop();
    if (watch != null) LocalFileSystem.getInstance().removeWatchedRoot(watch);
    watch = null;
    frame.removeWindowListener(frameListener);
    frame.removeComponentListener(geometryListener);
    WindowsIdentity.clearFrom(frame);
    frame.dispose();
    if (!project.isDisposed() && !ApplicationManager.getApplication().isExitInProgress()) {
      for (var file : open.keySet()) {
        manager.closeEditor(info(open.get(file)));
        preserveOtherView(file);
      }
    }
    open.clear();
    Disposer.dispose(lifetime);
  }
}
