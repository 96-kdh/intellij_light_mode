package org.lighteditfolder;

import com.intellij.ide.CopyProvider;
import com.intellij.ide.PasteProvider;
import com.intellij.ide.dnd.FileCopyPasteUtil;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.vfs.LocalFileSystem;
import org.jetbrains.annotations.NotNull;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** File-list clipboard providers for IDEA's Copy/Paste actions; the clipboard never holds file contents. */
final class TreeClipboard implements CopyProvider, PasteProvider {
  private final Project project;
  private final FolderSidePanel side;
  private final List<Path> paths;

  TreeClipboard(Project project, FolderSidePanel side, List<Path> paths) {
    this.project = project;
    this.side = side;
    this.paths = List.copyOf(paths);
  }

  @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }
  @Override public boolean isCopyVisible(@NotNull DataContext ctx) { return !paths.isEmpty(); }
  @Override public boolean isCopyEnabled(@NotNull DataContext ctx) { return isCopyVisible(ctx) && FolderFeatures.options().allows("$Copy"); }
  @Override public boolean isPastePossible(@NotNull DataContext ctx) { return paths.size() == 1 && FolderFeatures.options().allows("$Paste"); }
  @Override public boolean isPasteEnabled(@NotNull DataContext ctx) {
    return isPastePossible(ctx) && CopyPasteManager.getInstance().areDataFlavorsAvailable(DataFlavor.javaFileListFlavor);
  }

  @Override public void performCopy(@NotNull DataContext ctx) {
    if (isCopyEnabled(ctx)) CopyPasteManager.getInstance().setContents(new FileList(paths.stream().map(Path::toFile).toList()));
  }

  private record FileList(List<File> files) implements Transferable {
    @Override public DataFlavor[] getTransferDataFlavors() { return new DataFlavor[]{DataFlavor.javaFileListFlavor}; }
    @Override public boolean isDataFlavorSupported(DataFlavor flavor) { return DataFlavor.javaFileListFlavor.equals(flavor); }
    @Override public Object getTransferData(DataFlavor flavor) throws UnsupportedFlavorException {
      if (!isDataFlavorSupported(flavor)) throw new UnsupportedFlavorException(flavor);
      return files;
    }
  }

  @Override public void performPaste(@NotNull DataContext ctx) {
    if (!isPasteEnabled(ctx)) return;
    var sources = FileCopyPasteUtil.getFiles(CopyPasteManager.getInstance().getContents());
    if (sources == null || sources.isEmpty()) return;
    Path selected = paths.getFirst();
    if (!Files.exists(selected)) return;
    Path destination = Files.isDirectory(selected) ? selected : selected.getParent();
    try {
      ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
        copyInto(sources, destination);
        return true;
      }, "Copy Files", true, project);
    } catch (IOException ex) {
      Messages.showErrorDialog(side, ex.getLocalizedMessage(), "Paste Files");
    } finally {
      LocalFileSystem.getInstance().refreshNioFiles(List.of(destination), true, false, null);
      var root = side.getRoot();
      if (root != null && side.isShowing()) side.load(root);
    }
  }

  static void copyInto(List<Path> sources, Path destination) throws IOException {
    var selected = new LinkedHashSet<Path>();
    for (Path source : sources) selected.add(source.toAbsolutePath().normalize());
    List<Path> topLevel = selected.stream().filter(path -> !hasSelectedParent(path, selected)).toList();
    if (topLevel.isEmpty()) return;
    Path target = destination.toRealPath();
    var names = new LinkedHashSet<Path>();
    for (Path source : topLevel) {
      Path name = source.getFileName();
      if (name == null || !Files.exists(source, LinkOption.NOFOLLOW_LINKS)) throw new NoSuchFileException(source.toString());
      if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) && target.startsWith(source.toRealPath()))
        throw new IOException("폴더를 자기 자신이나 하위 폴더에 복사할 수 없습니다. " + source);
      if (!names.add(name) || Files.exists(target.resolve(name), LinkOption.NOFOLLOW_LINKS))
        throw new FileAlreadyExistsException(target.resolve(name).toString(), null, "같은 이름의 파일 또는 폴더가 이미 있습니다.");
    }
    // Publish each completed copy with a no-overwrite move. A cancellation never exposes a truncated destination file.
    Path staging = Files.createTempDirectory(target, ".lightedit-copy-");
    try {
      for (Path source : topLevel) {
        ProgressManager.checkCanceled();
        copyEntry(source, staging.resolve(source.getFileName()));
      }
      ProgressManager.checkCanceled();
      for (Path name : names) Files.move(staging.resolve(name), target.resolve(name));
    } finally {
      NioFiles.deleteRecursively(staging);
    }
  }

  private static void copyEntry(Path source, Path destination) throws IOException {
    Files.walkFileTree(source, new SimpleFileVisitor<>() {
      @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
        ProgressManager.checkCanceled();
        // Windows junctions can be reported as directories even when FOLLOW_LINKS is off.
        if (attrs.isOther() && !dir.toRealPath().equals(dir.toRealPath(LinkOption.NOFOLLOW_LINKS)))
          throw new IOException("다른 디렉터리로 연결되는 경로입니다. " + dir);
        Files.createDirectory(destination.resolve(source.relativize(dir)));
        return FileVisitResult.CONTINUE;
      }

      @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
        ProgressManager.checkCanceled();
        Files.copy(file, destination.resolve(source.relativize(file)), LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES);
        return FileVisitResult.CONTINUE;
      }
    });
  }

  private static boolean hasSelectedParent(Path path, Set<Path> selected) {
    for (Path parent = path.getParent(); parent != null; parent = parent.getParent()) if (selected.contains(parent)) return true;
    return false;
  }
}
