package org.lighteditfolder;

import com.intellij.openapi.wm.impl.IdeFrameDecorator;
import com.intellij.openapi.wm.impl.IdeGlassPaneImpl;
import com.intellij.openapi.wm.impl.IdeRootPane;
import com.intellij.openapi.wm.impl.customFrameDecorations.header.CustomHeader;
import com.intellij.openapi.wm.impl.customFrameDecorations.header.DefaultFrameHeader;

import javax.swing.JFrame;
import javax.swing.JMenuBar;

/** All folder editors use the same frame and the platform's themed window controls. */
final class FolderFrame extends JFrame {
  private final boolean customHeader = IdeFrameDecorator.Companion.isCustomDecorationActive();

  FolderFrame() {
    setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
    if (customHeader) {
      var root = new IdeRootPane();
      setRootPane(root);
      root.installCustomFrameTitle$intellij_platform_ide_impl(new DefaultFrameHeader(this, false));
    }
    setGlassPane(new IdeGlassPaneImpl(getRootPane(), true));
  }

  void setEditorMenu(JMenuBar menu) {
    // The platform's decorated root normally overlays its floating menu on the editor.
    // The folder menu needs a row of its own between the title bar and the editor.
    if (getRootPane() instanceof IdeRootPane root) root.installToolbar$intellij_platform_ide_impl(menu);
    else setJMenuBar(menu);
  }

  @Override public void addNotify() {
    if (customHeader) CustomHeader.Companion.enableCustomHeader(this);
    super.addNotify();
  }
}
