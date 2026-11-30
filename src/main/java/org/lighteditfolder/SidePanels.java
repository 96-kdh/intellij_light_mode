package org.lighteditfolder;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.WindowManager;
import com.intellij.ui.OnePixelSplitter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;

/**
 * Puts {@link FolderSidePanel} into the LightEdit window.
 * <p>
 * The LightEdit window has no tool-window area and its editor panel is internal, so there is no API for this:
 * the editor panel is found by class name and wrapped in a splitter with the tree on the left.
 * If a future IntelliJ renames that class, the panel simply doesn't appear (logged), and the shortcuts keep working.
 */
final class SidePanels {
  private static final Logger LOG = Logger.getInstance(SidePanels.class);
  private static final String EDITOR_PANEL_CLASS = "com.intellij.ide.lightEdit.LightEditPanel";
  private static final String SPLITTER_NAME = "LightFolder.Splitter";
  private static final int RETRY_MS = 200;
  private static final int MAX_ATTEMPTS = 15;

  private SidePanels() {
  }

  static void applyFeatures() {
    var service = com.intellij.openapi.application.ApplicationManager.getApplication()
      .getServiceIfCreated(com.intellij.ide.lightEdit.LightEditService.class);
    Project project = service == null ? null : service.getProject();
    if (project == null || project.isDisposed()) return;
    if (FolderFeatures.options().tree()) {
      Path root = LightFolderSettings.getInstance().getRoot();
      if (root != null) show(project, root, false);
    } else {
      OnePixelSplitter splitter = installedSplitter(project);
      if (splitter != null) splitter.getFirstComponent().setVisible(false);
    }
  }

  /** Shows the side panel for {@code root} in the LightEdit window, waiting for the window to be laid out if needed. */
  static void show(@NotNull Project lightProject, @NotNull Path root, boolean focus) {
    tryShow(lightProject, root, focus, 1);
  }

  private static void tryShow(Project lightProject, Path root, boolean focus, int attempt) {
    if (lightProject.isDisposed() || !FolderFeatures.options().tree()) return;
    OnePixelSplitter splitter = installedSplitter(lightProject);
    if (splitter == null) splitter = install(lightProject);
    if (splitter == null) {
      if (attempt < MAX_ATTEMPTS) {
        Timer timer = new Timer(RETRY_MS, e -> tryShow(lightProject, root, focus, attempt + 1));
        timer.setRepeats(false);
        timer.start();
      }
      else {
        LOG.warn("LightEdit editor panel not found; folder side panel not shown");
      }
      return;
    }
    FolderSidePanel panel = (FolderSidePanel)splitter.getFirstComponent();
    panel.setVisible(true);
    if (!root.equals(panel.getRoot())) panel.load(root);
    if (focus) panel.focusTree();
  }

  /** Alt+1: hides the panel if it is showing, otherwise shows and focuses it. */
  static void toggle(@NotNull Project lightProject, @NotNull Path root) {
    OnePixelSplitter splitter = installedSplitter(lightProject);
    if (splitter != null && splitter.getFirstComponent().isVisible()) {
      splitter.getFirstComponent().setVisible(false);
      return;
    }
    show(lightProject, root, true);
  }

  private static @Nullable OnePixelSplitter install(Project lightProject) {
    JFrame frame = WindowManager.getInstance().getFrame(lightProject);
    Component editorPanel = frame == null ? null : find(frame.getRootPane(), EDITOR_PANEL_CLASS);
    if (editorPanel == null || editorPanel.getParent() == null) return null;

    Container parent = editorPanel.getParent();
    Object constraints = parent.getLayout() instanceof BorderLayout layout ? layout.getConstraints(editorPanel) : null;
    int index = indexOf(parent, editorPanel);
    parent.remove(editorPanel);

    OnePixelSplitter splitter = new OnePixelSplitter(false, SPLITTER_NAME, 0.22f);
    splitter.setName(SPLITTER_NAME);
    splitter.setFirstComponent(new FolderSidePanel(lightProject));
    splitter.setSecondComponent((JComponent)editorPanel);
    parent.add(splitter, constraints, index);
    parent.revalidate();
    parent.repaint();
    return splitter;
  }

  private static @Nullable OnePixelSplitter installedSplitter(Project lightProject) {
    JFrame frame = WindowManager.getInstance().getFrame(lightProject);
    if (frame == null) return null;
    Component found = findByName(frame.getRootPane(), SPLITTER_NAME);
    return found instanceof OnePixelSplitter splitter ? splitter : null;
  }

  private static @Nullable Component find(Component component, String className) {
    if (component.getClass().getName().equals(className)) return component;
    if (component instanceof Container container) {
      for (Component child : container.getComponents()) {
        Component found = find(child, className);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static @Nullable Component findByName(Component component, String name) {
    if (name.equals(component.getName())) return component;
    if (component instanceof Container container) {
      for (Component child : container.getComponents()) {
        Component found = findByName(child, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static int indexOf(Container parent, Component child) {
    Component[] children = parent.getComponents();
    for (int i = 0; i < children.length; i++) {
      if (children[i] == child) return i;
    }
    return -1;
  }
}
