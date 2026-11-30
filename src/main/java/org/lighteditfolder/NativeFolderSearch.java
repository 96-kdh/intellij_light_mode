package org.lighteditfolder;

import com.intellij.find.*;
import com.intellij.find.impl.FindPopupItem;
import com.intellij.find.impl.FindPopupPanel;
import com.intellij.find.impl.FindUIHelper;
import com.intellij.ide.IdeEventQueue;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.keymap.KeymapUtil;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.impl.IdeGlassPaneEx;
import com.intellij.ui.PopupBorder;
import com.intellij.ui.WindowDeactivationManager;
import com.intellij.ui.WindowMoveListener;
import com.intellij.ui.WindowResizeListenerEx;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.border.Border;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** The platform owns the search controls, result list and preview. Each host supplies its own folder and navigation. */
final class NativeFolderSearch extends DialogWrapper {
  private final Project project;
  private final FolderWindow window;
  private final Component origin;
  private final FolderSearchScopeProvider.FolderScope scope;
  private final FindModel model = new FindModel();
  private final FindPopupPanel panel;
  private final JTextArea query;
  private final JTable results;
  private final JButton replaceSelected;
  private final Method applyControls;
  private final AtomicBoolean waitingForResults;
  private boolean closingFromOutside;

  static void open(Project project, FolderWindow window, Component focus, Path root, String selected, boolean replace) {
    Component parent = window == null ? focus : window.panel;
    try {
      var scope = ProgressManager.getInstance().runProcessWithProgressSynchronously(
        () -> FolderSearchScopeProvider.FolderScope.load(project, root), "검색할 파일 목록 읽는 중", true, project);
      if (scope == null || project.isDisposed() || window != null && window.isClosed()) return;
      var dialog = new NativeFolderSearch(project, window, parent, scope, selected, replace);
      dialog.show();
      dialog.query.selectAll();
      dialog.panel.scheduleResultsUpdate();
    } catch (IOException ex) {
      Messages.showErrorDialog(parent, ex.getLocalizedMessage(), "폴더 검색");
    }
  }

  private NativeFolderSearch(Project project, FolderWindow window, Component origin, FolderSearchScopeProvider.FolderScope scope,
                             String selected, boolean replace) {
    super(project, origin, true, IdeModalityType.MODELESS, false);
    this.project = project;
    this.window = window;
    this.origin = origin;
    this.scope = scope;
    FindSettings.getInstance().initModelBySetings(model);
    model.setMultipleFiles(true);
    model.setReplaceState(replace);
    if (selected != null) model.setStringToFind(selected);
    scope.configure(model);
    model.putUserData(FolderSearchScopeProvider.FOLDER, scope);
    new FindUIHelper(project, model, this::accept);
    panel = scope.panel;
    Disposer.register(getDisposable(), panel.getDisposable());
    // These host and control hooks have no public equivalent in the two supported builds.
    try {
      var host = FindPopupPanel.class.getDeclaredField("myDialog");
      host.setAccessible(true);
      host.set(panel, this);
      query = control("mySearchComponent", JTextArea.class);
      results = control("myResultsPreviewTable", JTable.class);
      replaceSelected = control("myReplaceSelectedButton", JButton.class);
      waitingForResults = control("myNeedReset", AtomicBoolean.class);
      applyControls = FindPopupPanel.class.getDeclaredMethod("applyTo", FindModel.class);
      applyControls.setAccessible(true);
      for (var listener : replaceSelected.getActionListeners()) replaceSelected.removeActionListener(listener);
      replaceSelected.addActionListener(e -> replaceSelection());
      for (String name : List.of("myOKButton", "myOKHintLabel", "myNewTabCheckbox")) control(name, JComponent.class).setVisible(false);
    } catch (ReflectiveOperationException ex) {
      Disposer.dispose(panel.getDisposable());
      throw new IllegalStateException("Incompatible IDEA Find in Files panel", ex);
    }
    panel.setPreferredSize(JBUI.size(850, 545));
    // DialogWrapper's component-parent peer defaults to modal even with an IDE modality argument.
    setModal(false);
    setUndecorated(true);
    init();
    getRootPane().setBorder(PopupBorder.Factory.create(true, true));
    getRootPane().putClientProperty("ComponentInModalWindowLikeContext", Boolean.TRUE);
    new WindowMoveListener(panel).installTo(panel).installTo(panel.getComponent(0));
    new WindowResizeListenerEx((IdeGlassPaneEx)getRootPane().getGlassPane(), getRootPane(), true).install(getDisposable());
    IdeEventQueue.getInstance().addDispatcher((IdeEventQueue.EventDispatcher)this::dispatch, getDisposable());
    // A component-owned dialog has no project on its peer. Supply the LightEdit project to IDEA's listener.
    WindowDeactivationManager.getInstance().addWindowDeactivationListener(getWindow(), project, getDisposable(), () -> {
      if (KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow() instanceof Frame) dismissFromOutside();
    });
  }

  private <T> T control(String name, Class<T> type) throws ReflectiveOperationException {
    var field = FindPopupPanel.class.getDeclaredField(name);
    field.setAccessible(true);
    return type.cast(field.get(panel));
  }

  private FindModel controls() {
    var current = model.clone();
    try { applyControls.invoke(panel, current); }
    catch (ReflectiveOperationException ex) { throw new IllegalStateException("Cannot read IDEA search controls", ex); }
    return current;
  }

  @Override protected JComponent createCenterPanel() { return panel; }
  @Override protected @Nullable JComponent createSouthPanel() { return null; }
  @Override protected @Nullable Border createContentPaneBorder() { return null; }
  @Override public JComponent getPreferredFocusedComponent() { return query; }
  @Override protected String getDimensionServiceKey() { return "LightFolder.FindInFiles"; }

  private void dismissFromOutside() {
    if (!isShowing() || isDisposed()) return;
    closingFromOutside = true;
    try { panel.closeIfPossible(); } // IDEA handles the Pin button and open search dropdowns.
    finally { closingFromOutside = false; }
  }

  private boolean dispatch(AWTEvent event) {
    if (!(event.getSource() instanceof Component c)) return false;
    Window target = c instanceof Window w ? w : SwingUtilities.getWindowAncestor(c);
    if (target != getWindow()) {
      // Secondary folder frames are plain JFrames, outside IDEA's project-frame focus tracking.
      if (target instanceof Frame && event instanceof MouseEvent mouse && mouse.getID() == MouseEvent.MOUSE_PRESSED) dismissFromOutside();
      return false;
    }
    if (event instanceof MouseEvent mouse && c == results && SwingUtilities.isLeftMouseButton(mouse) && mouse.getClickCount() == 2) {
      if (mouse.getID() == MouseEvent.MOUSE_PRESSED) {
        int row = results.rowAtPoint(mouse.getPoint());
        if (row >= 0) { results.setRowSelectionInterval(row, row); navigate(); }
      }
      return true;
    }
    if (!(event instanceof KeyEvent key) || key.getID() != KeyEvent.KEY_PRESSED ||
        MenuSelectionManager.defaultManager().getSelectedPath().length != 0) return false;
    boolean find = KeymapUtil.isEventForAction(key, "FindInPath");
    boolean replace = KeymapUtil.isEventForAction(key, "ReplaceInPath");
    if (find || replace) {
      model.copyFrom(controls());
      model.setReplaceState(replace);
      panel.initByModel();
      panel.scheduleResultsUpdate();
      query.requestFocusInWindow();
      return true;
    }
    if (key.getKeyCode() == KeyEvent.VK_ESCAPE && key.getModifiersEx() == 0) {
      doCancelAction();
      return true;
    }
    // The full project's Find tool window has no host here. Keep the live results on screen.
    if (key.getKeyCode() == KeyEvent.VK_ENTER && key.getModifiersEx() == Toolkit.getDefaultToolkit().getMenuShortcutKeyMaskEx()) return true;
    if (key.getKeyCode() == KeyEvent.VK_ENTER && key.getModifiersEx() == 0 && !model.isReplaceState() &&
        (c == query || c == results)) {
      navigate();
      return true;
    }
    return false;
  }

  private List<UsageInfo> selection() {
    var usages = new ArrayList<UsageInfo>();
    for (int row : results.getSelectedRows()) {
      var item = (FindPopupItem)results.getValueAt(row, 0);
      for (var info : item.getUsage().getMergedInfos()) if (scope.includes(info.getVirtualFile())) usages.add(info);
    }
    return usages;
  }

  private void navigate() {
    var usages = selection();
    if (usages.isEmpty()) return;
    var info = usages.getFirst();
    var file = info.getVirtualFile();
    var document = FileDocumentManager.getInstance().getDocument(file);
    int offset = info.getNavigationOffset();
    if (document == null || offset < 0 || offset > document.getTextLength()) return;
    int line = document.getLineNumber(offset), column = offset - document.getLineStartOffset(line);
    close(OK_EXIT_CODE);
    if (window == null) LightFolder.open(file.toNioPath(), line, column);
    else if (!window.isClosed()) window.open(file.toNioPath(), line, column);
  }

  private void replaceSelection() {
    if (!model.isReplaceState() || waitingForResults.get()) return;
    // The platform debounces preview updates. Read freshly typed replacement text before the timer fires.
    var current = controls();
    if (!current.noRestartSearchNeeded(model)) {
      panel.scheduleResultsUpdate();
      return;
    }
    var matches = selection();
    ApplicationManager.getApplication().invokeLater(() -> {
      if (isDisposed()) return;
      FolderReplacements.selected(project, scope, window, panel, current, matches);
      panel.scheduleResultsUpdate();
    }, ModalityState.nonModal(), project.getDisposed());
  }

  private void accept() {
    if (model.isReplaceState() && !model.isPromptOnReplace()) {
      var current = model.clone();
      // The stock popup closes immediately after accepting. Run from a write-safe IDE event owned by the folder frame.
      ApplicationManager.getApplication().invokeLater(() -> {
        if (window == null || !window.isClosed()) FolderReplacements.all(project, scope, window, origin, current);
      }, ModalityState.nonModal(), project.getDisposed());
    }
  }

  @Override protected void dispose() {
    if (query != null && !project.isDisposed()) {
      var history = FindInProjectSettings.getInstance(project);
      if (!query.getText().isEmpty()) history.addStringToFind(query.getText());
      if (model.isReplaceState() && !model.getStringToReplace().isEmpty()) history.addStringToReplace(model.getStringToReplace());
      var settings = FindSettings.getInstance();
      settings.setCaseSensitive(model.isCaseSensitive());
      settings.setWholeWordsOnly(model.isWholeWordsOnly());
      settings.setRegularExpressions(model.isRegularExpressions());
      settings.setFileMask(model.getFileFilter());
    }
    super.dispose();
    if (closingFromOutside) return;
    if (window != null && !window.isClosed()) window.actionTarget().requestFocusInWindow();
    else if (origin != null && origin.isShowing()) origin.requestFocusInWindow();
  }
}
