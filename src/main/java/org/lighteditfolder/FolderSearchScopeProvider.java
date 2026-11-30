package org.lighteditfolder;

import com.intellij.find.FindModel;
import com.intellij.find.FindSettings;
import com.intellij.find.impl.FindPopupPanel;
import com.intellij.find.impl.FindPopupScopeUI;
import com.intellij.find.impl.FindPopupScopeUIProviderImpl;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.search.GlobalSearchScope;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;

/** Only our explicitly marked find models receive a folder scope. All other popups use IDEA's provider. */
public final class FolderSearchScopeProvider extends FindPopupScopeUIProviderImpl {
  static final Key<FolderScope> FOLDER = Key.create("LightEditFolder.searchScope");

  @Override public @NotNull FindPopupScopeUI create(@NotNull FindPopupPanel panel) {
    FolderScope folder = panel.getHelper().getModel().getUserData(FOLDER);
    if (folder == null) return super.create(panel);
    folder.panel = panel;
    return folder;
  }

  static final class FolderScope implements FindPopupScopeUI {
    final Path root;
    final Path realRoot;
    final GlobalSearchScope files;
    FindPopupPanel panel;
    private final ScopeType type = new ScopeType("LightEditFolder", () -> "Directory", AllIcons.Nodes.Folder);

    private FolderScope(Path root, Path realRoot, GlobalSearchScope files) {
      this.root = root;
      this.realRoot = realRoot;
      this.files = files;
    }

    static FolderScope load(Project project, Path root) throws IOException {
      var vfs = LocalFileSystem.getInstance();
      // The stock preview formats paths relative to the synthetic LightEdit project.
      Path base = PathManager.getConfigDir().resolve("light-edit");
      if (project.getBaseDir() == null && base.equals(Path.of(project.getBasePath()))) {
        vfs.refreshAndFindFileByNioFile(Files.createDirectories(base));
      }
      Path realRoot = root.toRealPath();
      VirtualFile rootFile = vfs.refreshAndFindFileByNioFile(root);
      if (rootFile == null) throw new IOException("폴더를 찾을 수 없습니다: " + root);
      var files = new ArrayList<VirtualFile>();
      for (String relative : FolderFiles.list(root)) {
        ProgressManager.checkCanceled();
        VirtualFile file = rootFile.findFileByRelativePath(relative);
        if (file == null) file = vfs.refreshAndFindFileByNioFile(root.resolve(relative));
        if (file == null || file.isDirectory()) continue;
        VirtualFile canonical = file.getCanonicalFile();
        if (canonical == file || canonical != null && canonical.toNioPath().equals(realRoot.resolve(relative))) files.add(file);
      }
      return new FolderScope(root, realRoot, GlobalSearchScope.filesScope(project, files, root.toString()));
    }

    boolean includes(VirtualFile file) {
      if (file == null || !file.isValid() || !file.isInLocalFileSystem() || !files.contains(file)) return false;
      Path path = file.toNioPath();
      try { return path.startsWith(root) && path.toRealPath().equals(realRoot.resolve(root.relativize(path))); }
      catch (IOException ignored) { return false; }
    }

    boolean stillListed(Collection<VirtualFile> targets) throws IOException {
      // A file may have been moved or gitignored since the popup opened. Recheck once before a write.
      var remaining = new HashSet<String>();
      for (var file : targets) {
        if (!includes(file)) return false;
        remaining.add(root.relativize(file.toNioPath()).toString().replace('\\', '/'));
      }
      for (String path : FolderFiles.list(root)) remaining.remove(path);
      return remaining.isEmpty();
    }

    @Override @SuppressWarnings("unchecked")
    public Pair<ScopeType, JComponent> @NotNull [] getComponents() {
      return new Pair[]{Pair.create(type, new JLabel(root.toString()))};
    }
    @Override public @NotNull ScopeType initByModel(@NotNull FindModel model) { return type; }
    @Override public void applyTo(@NotNull FindSettings settings, @NotNull ScopeType selected) {}
    @Override public void applyTo(@NotNull FindModel model, @NotNull ScopeType selected) {
      configure(model);
    }
    void configure(FindModel model) {
      model.setProjectScope(false);
      model.setDirectoryName(null);
      model.setModuleName(null);
      model.setCustomScope(true);
      model.setCustomScopeName(root.toString());
      model.setCustomScope(files);
    }
    @Override public boolean hideAllPopups() { return false; }
  }
}
