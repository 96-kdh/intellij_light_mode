package org.lighteditfolder;

import com.intellij.ide.IdeEventQueue;
import com.intellij.ide.AppLifecycleListener;
import com.intellij.ide.lightEdit.LightEdit;
import com.intellij.ide.lightEdit.LightEditService;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.application.ApplicationListener;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.WriteIntentReadAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCopyEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent;
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent;
import com.intellij.openapi.wm.IdeFrame;
import com.intellij.openapi.wm.WindowManager;
import com.intellij.openapi.wm.ex.WindowManagerListener;
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

@Service(Service.Level.APP)
public final class FolderWindows implements Disposable {
  private static final Logger LOG = Logger.getInstance(FolderWindows.class);
  private final LinkedHashMap<Path, FolderWindow> windows = new LinkedHashMap<>();
  private FolderWindow lastActive;
  private boolean registered;
  private final java.util.Set<FolderWindow> closing = new java.util.HashSet<>();

  static boolean shared() { return Boolean.getBoolean("lightedit.folder.shared"); }
  static FolderWindows get() { return ApplicationManager.getApplication().getService(FolderWindows.class); }
  boolean hasWindows() { return !windows.isEmpty(); }
  void featuresChanged() { windows.values().forEach(FolderWindow::applyFeatures); }

  static @Nullable FolderWindow context(AnActionEvent event) {
    if (!shared() || (event.getProject() != null && !LightEdit.owns(event.getProject()))) return null;
    return get().byComponent(event.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT));
  }

  FolderWindow byComponent(@Nullable Component component) {
    Window frame = component instanceof Window w ? w : component == null ? null : SwingUtilities.getWindowAncestor(component);
    if (frame == null) frame = KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow();
    for (Window w = frame; w != null; w = w.getOwner()) {
      if (w instanceof FolderWelcomeProvider.Frame) return null;
      for (FolderWindow item : windows.values()) if (item.frame == w) return item;
    }
    return lastActive;
  }

  void activated(FolderWindow window) { lastActive = window; window.git.refresh(); }

  private record DiskChange(@Nullable Path before, Path path, boolean structural, boolean deleted) {}

  private void diskChanged(List<DiskChange> changes) {
    if (windows.isEmpty()) return;
    var trees = new java.util.HashSet<FolderWindow>();
    var git = new java.util.HashSet<FolderWindow>();
    for (DiskChange change : changes) {
      if (change.before != null && windows.values().stream().anyMatch(w -> w.followsMove(change.before, change.path))) {
        filesChanged(change.before, change.path, null);
        continue;
      }
      for (FolderWindow w : windows.values()) {
        if (change.deleted) w.filesDeleted(change.path);
        if (!w.git.observes(change.path)) continue;
        git.add(w);
        if ((change.structural && change.path.startsWith(w.root) && !change.path.startsWith(w.root.resolve(".git"))) ||
            change.path.endsWith(".gitignore") || change.path.endsWith(".git/info/exclude") || change.path.endsWith(".git/index")) trees.add(w);
      }
    }
    git.forEach(w -> w.git.refresh());
    trees.forEach(FolderWindow::refreshTreeSoon);
  }

  void filesChanged(@Nullable Path previous, Path next, @Nullable FolderWindow origin) {
    if (previous != null) LightFolderSettings.getInstance().movePaths(previous, next);
    var current = List.copyOf(windows.values());
    for (FolderWindow window : current) window.filesChanged(previous, next, window == origin);
    if (previous != null) {
      windows.clear();
      for (FolderWindow window : current) windows.put(window.root, window);
    }
  }

  void open(Path requested) {
    Path path;
    try { path = requested.toRealPath(); }
    catch (IOException e) { throw new IllegalArgumentException("Cannot open folder " + requested, e); }
    FolderWindow existing = windows.get(path);
    if (existing != null) {
      existing.activate();
      LegacySession.record(path);
      return;
    }
    Project project = lightEditProject();
    if (!registered) {
      registered = true;
      IdeEventQueue.getInstance().addDispatcher((IdeEventQueue.EventDispatcher)this::dispatch, this);
      ApplicationManager.getApplication().addApplicationListener(new ApplicationListener() {
        @Override public boolean canExitApplication() { return mayExit(); }
      }, this);
      ApplicationManager.getApplication().getMessageBus().connect(this).subscribe(AppLifecycleListener.TOPIC, new AppLifecycleListener() {
        @Override public void appWillBeClosed(boolean restart) { releaseWindows(); }
      });
      ApplicationManager.getApplication().getMessageBus().connect(this).subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
        @Override public void after(@NotNull List<? extends VFileEvent> events) {
          var changes = new ArrayList<DiskChange>();
          for (VFileEvent event : events) {
            if (!"file".equals(event.getFileSystem().getProtocol()) || event.getRequestor() instanceof TreeFileActions) continue;
            if (event instanceof VFilePropertyChangeEvent rename && VirtualFile.PROP_NAME.equals(rename.getPropertyName())) {
              changes.add(new DiskChange(Path.of(rename.getOldPath()), Path.of(rename.getNewPath()), true, false));
            } else if (event instanceof VFileMoveEvent move) {
              changes.add(new DiskChange(Path.of(move.getOldPath()), Path.of(move.getNewPath()), true, false));
            } else {
              boolean structural = event instanceof VFileCreateEvent || event instanceof VFileDeleteEvent || event instanceof VFileCopyEvent;
              changes.add(new DiskChange(null, Path.of(event.getPath()), structural, event instanceof VFileDeleteEvent));
            }
          }
          if (!changes.isEmpty()) ApplicationManager.getApplication().invokeLater(() -> diskChanged(changes), ModalityState.any());
        }
      });
    }
    var settings = LightFolderSettings.getInstance();
    var state = settings.session(path);
    if (state == null) state = LegacySession.read(path);
    FolderWindow window = new FolderWindow(this, project, path);
    windows.put(path, window);
    try {
      window.show(state, windows.size() - 1);
      settings.remember(path);
      LegacySession.record(path);
      window.activate();
      LOG.info("Opened shared LightEdit window: " + path + " (" + windows.size() + " visible)");
    }
    catch (RuntimeException ex) {
      windows.remove(path);
      window.release();
      throw ex;
    }
  }

  private static Project lightEditProject() {
    var service = LightEditService.getInstance();
    var manager = WindowManager.getInstance();
    Project project = service.getProject();
    if (project != null && manager.getFrame(project) != null) return project;

    // Bundled editor notifications use the singleton LightEdit frame even when the file editor lives in another window.
    // Let IDEA initialize that frame without presenting it as another folder window.
    var connection = ApplicationManager.getApplication().getMessageBus().connect();
    try {
      connection.subscribe(WindowManagerListener.Companion.getTOPIC(), () -> {
        JFrame frame = manager.getFrame(service.getProject());
        if (frame == null || frame.isVisible()) return;
        frame.setAutoRequestFocus(false);
        WindowsIdentity.setCloaked(frame, true);
      });
      service.showEditorWindow();
      project = service.getProject();
      if (project == null || manager.getFrame(project) == null) throw new IllegalStateException("LightEdit did not initialize");
      return project;
    } finally {
      connection.disconnect();
      JFrame frame = manager.getFrame(service.getProject());
      if (frame != null) {
        frame.setVisible(false);
        WindowsIdentity.setCloaked(frame, false);
        frame.setAutoRequestFocus(true);
      }
    }
  }

  private boolean dispatch(AWTEvent event) {
    if (event instanceof KeyEvent k && k.getID() == KeyEvent.KEY_PRESSED && !k.isConsumed()
        && MenuSelectionManager.defaultManager().getSelectedPath().length == 0) {
      Window source = SwingUtilities.getWindowAncestor(k.getComponent());
      for (FolderWindow w : windows.values()) {
        if (source == w.frame && w.shortcut(k)) { k.consume(); return true; }
      }
    }
    return false;
  }

  boolean otherView(FolderWindow origin, VirtualFile file) {
    for (var window : windows.values()) if (window != origin && window.hasFile(file)) return true;
    return false;
  }

  void close(FolderWindow window) {
    if (!closing.add(window)) return;
    ApplicationManager.getApplication().invokeLater(() -> {
      try { WriteIntentReadAction.run((Runnable)() -> closeOnEdt(window)); }
      finally { closing.remove(window); }
    }, ModalityState.nonModal());
  }

  private void closeOnEdt(FolderWindow window) {
    if (windows.get(window.root) != window || !window.confirmClose(false)) return;
    window.remember();
    windows.remove(window.root);
    if (window == lastActive) lastActive = windows.values().stream().reduce((a, b) -> b).orElse(null);
    window.release();
    exitIfIdle();
  }

  void exitIfIdle() {
    if (hasWindows() || WelcomeFrame.getInstance() != null || ProjectManager.getInstance().getOpenProjects().length > 0) return;
    for (Window window : Window.getWindows()) {
      if (window.isShowing() && window instanceof IdeFrame frame && LightEdit.owns(frame.getProject())) return;
    }
    ApplicationManager.getApplication().exit();
  }

  private boolean mayExit() {
    for (FolderWindow window : List.copyOf(windows.values())) {
      if (!window.confirmClose(true)) return false;
      window.remember();
    }
    return true;
  }

  private void releaseWindows() {
    for (var window : new ArrayList<>(windows.values())) window.release();
    windows.clear();
    lastActive = null;
  }

  @Override public void dispose() { releaseWindows(); }
}
