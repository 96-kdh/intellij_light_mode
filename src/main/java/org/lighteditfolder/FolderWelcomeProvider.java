package org.lighteditfolder;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.ide.IdeBundle;
import com.intellij.ide.ui.LafManagerListener;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.IdeFrame;
import com.intellij.openapi.wm.WelcomeFrameProvider;
import com.intellij.openapi.wm.WelcomeTabFactory;
import com.intellij.openapi.wm.impl.welcomeScreen.*;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** The ordinary IDEA profile falls through to its own welcome-frame provider. */
public final class FolderWelcomeProvider implements WelcomeFrameProvider {
  @Override public @Nullable IdeFrame createFrame() {
    return FolderWindows.shared() ? new Frame() : null;
  }

  static void showWelcome() {
    boolean alreadyOpen = WelcomeFrame.getInstance() instanceof Frame;
    WelcomeFrame.showNow();
    if (WelcomeFrame.getInstance() instanceof Frame frame) {
      frame.setExtendedState(frame.getExtendedState() & ~JFrame.ICONIFIED);
      var screen = (Screen)frame.getScreen();
      screen.switchToProjectsTab();
      if (alreadyOpen) screen.projects.refresh();
      frame.toFront();
      frame.requestFocus();
    }
  }

  static void dismiss() {
    if (WelcomeFrame.getInstance() instanceof Frame frame) frame.dispose();
  }

  static boolean isContext(AnActionEvent event) {
    if (!FolderWindows.shared() || !(WelcomeFrame.getInstance() instanceof Frame frame)) return false;
    Component c = event.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT);
    return c == null ? frame.isActive() : c == frame || SwingUtilities.isDescendingFrom(c, frame);
  }

  static void choose() {
    if (!(WelcomeFrame.getInstance() instanceof Frame frame)) return;
    var descriptor = new FileChooserDescriptor(false, true, false, false, false, true);
    descriptor.setTitle(IdeBundle.message("title.open.project"));
    FileChooser.chooseFiles(descriptor, null, frame, null,
      files -> open(files.stream().map(VirtualFile::toNioPath).toList()));
  }

  static boolean open(List<Path> paths) {
    if (paths.isEmpty()) return false;
    try {
      FolderStarter.openFolders(paths);
      return true;
    } catch (IOException | RuntimeException e) {
      Messages.showErrorDialog(e.getLocalizedMessage(), "LightEdit");
      return false;
    }
  }

  static final TransferHandler FOLDER_DROP = new TransferHandler() {
    @Override public boolean canImport(TransferSupport support) {
      return support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
    }

    @Override public boolean importData(TransferSupport support) {
      if (!canImport(support)) return false;
      try {
        var files = (List<?>)support.getTransferable().getTransferData(DataFlavor.javaFileListFlavor);
        return open(files.stream().map(File.class::cast).map(File::toPath).toList());
      } catch (java.awt.datatransfer.UnsupportedFlavorException | IOException e) { return false; }
    }
  };

  static final class Frame extends FlatWelcomeFrame {
    Frame() {
      super(new Screen(new FolderWelcomeProjects()));
      setTitle("Welcome to LightEdit");
      getRootPane().setTransferHandler(FOLDER_DROP);
      getRootPane().registerKeyboardAction(e -> choose(), KeyStroke.getKeyStroke("control O"), JComponent.WHEN_IN_FOCUSED_WINDOW);
      addWindowListener(new WindowAdapter() {
        @Override public void windowOpened(WindowEvent e) { WindowsIdentity.applyTo(Frame.this); }
      });
      var app = ApplicationManager.getApplication();
      app.getMessageBus().connect(getScreen()).subscribe(LafManagerListener.TOPIC, source -> app.invokeLater(() -> {
        if (isDisplayable()) {
          setTitle("Welcome to LightEdit");
          WindowsIdentity.applyTo(this);
        }
      }));
    }

    @Override protected void setupCloseAction() {
      setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
      addWindowListener(new WindowAdapter() {
        @Override public void windowClosing(WindowEvent e) {
          // A LightEdit editor is not in ProjectManager's ordinary open-project collection.
          if (FolderWindows.get().hasWindows() || ProjectManager.getInstance().getOpenProjects().length != 0) dispose();
          else ApplicationManager.getApplication().exit();
        }
      });
    }
  }

  private static final class Screen extends TabbedWelcomeScreen {
    private final FolderWelcomeProjects projects;

    Screen(FolderWelcomeProjects projects) {
      super(List.<WelcomeTabFactory>of(projects, new CustomizeTabFactory(), new PluginsTabFactory()),
            new TreeWelcomeScreenLeftPanel(), true, true);
      this.projects = projects;
    }

    @Override public void switchToProjectsTab() { selectTab(projects.tab); }

    // Native tab-extension changes must not reintroduce the full-project Open/Import actions here.
    @Override public void loadTabs() { projects.refresh(); }
  }
}
