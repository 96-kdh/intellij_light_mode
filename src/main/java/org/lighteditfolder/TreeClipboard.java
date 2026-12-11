package org.lighteditfolder;

import com.intellij.ide.CopyProvider;
import com.intellij.ide.CutProvider;
import com.intellij.ide.PasteProvider;
import com.intellij.ide.dnd.FileCopyPasteUtil;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.Transferable;
import java.awt.datatransfer.UnsupportedFlavorException;
import java.io.File;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.stream.Collectors;

/**
 * File-list clipboard providers for IDEA's Copy/Cut/Paste actions; the clipboard never holds file contents.
 * Pasting after Cut moves through the VFS, so open tabs follow the moved files.
 * DumbAware because LightEdit's project is always dumb and Cut/Delete skip providers that are not.
 */
final class TreeClipboard implements CopyProvider, CutProvider, PasteProvider, DumbAware {
  /** The file list most recently cut in any folder tree of this process. Copying anything else replaces it. */
  private static @Nullable List<Path> cut;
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
  @Override public boolean isCutVisible(@NotNull DataContext ctx) { return !paths.isEmpty(); }
  @Override public boolean isCutEnabled(@NotNull DataContext ctx) {
    Path root = side.getRoot();
    return isCutVisible(ctx) && root != null && !paths.contains(root) && FolderFeatures.options().allows("$Cut");
  }
  @Override public boolean isPastePossible(@NotNull DataContext ctx) { return paths.size() == 1 && FolderFeatures.options().allows("$Paste"); }
  @Override public boolean isPasteEnabled(@NotNull DataContext ctx) {
    return isPastePossible(ctx) && CopyPasteManager.getInstance().areDataFlavorsAvailable(DataFlavor.javaFileListFlavor);
  }

  @Override public void performCopy(@NotNull DataContext ctx) {
    if (!isCopyEnabled(ctx)) return;
    cut = null;
    CopyPasteManager.getInstance().setContents(new FileList(paths.stream().map(Path::toFile).toList()));
  }

  @Override public void performCut(@NotNull DataContext ctx) {
    if (!isCutEnabled(ctx)) return;
    var files = TreeDelete.topLevel(paths);
    CopyPasteManager.getInstance().setContents(new FileList(files.stream().map(Path::toFile).toList()));
    cut = files;
  }

  record FileList(List<File> files) implements Transferable {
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
    var pending = cut;
    boolean move = pending != null && normalized(pending).equals(normalized(sources));
    if (transfer(project, side, sources, destination, move) && move) {
      cut = null;
      CopyPasteManager.getInstance().setContents(new FileList(List.of()));
    }
  }

  private static List<Path> normalized(List<Path> paths) {
    return paths.stream().map(p -> p.toAbsolutePath().normalize()).sorted().toList();
  }

  /**
   * Copies or moves {@code sources} into {@code destination} for Paste and drag and drop.
   * A name already present in the destination is numbered only after the user agrees. Returns whether anything changed.
   */
  static boolean transfer(Project project, FolderSidePanel side, List<Path> sources, Path destination, boolean move) {
    String title = move ? "Move Files" : "Paste Files";
    boolean changed = false;
    try {
      var top = TreeDelete.topLevel(sources);
      if (move) top = top.stream().filter(p -> !destination.toAbsolutePath().normalize().equals(p.getParent())).toList();
      if (top.isEmpty()) return false;
      var clashes = clashes(top, destination);
      boolean number = false;
      if (!clashes.isEmpty()) {
        String names = clashes.stream().limit(10).collect(Collectors.joining("\n"));
        if (clashes.size() > 10) names += "\n… 외 " + (clashes.size() - 10) + "개";
        if (Messages.showOkCancelDialog(side, "대상 폴더에 같은 이름이 있습니다. 기존 항목은 그대로 두고 새 항목 이름에 번호를 붙일까요?\n\n" + names,
            title, "번호 붙이기", "취소", Messages.getQuestionIcon()) != Messages.OK) return false;
        number = true;
      }
      if (move) moveInto(project, top, destination, number);
      else {
        boolean numbered = number;
        var copied = top;
        ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
          copyInto(copied, destination, numbered);
          return true;
        }, "Copy Files", true, project);
      }
      changed = true;
    } catch (IOException | RuntimeException ex) {
      Messages.showErrorDialog(side, ex.getLocalizedMessage(), title);
    } finally {
      var refreshed = new ArrayList<Path>(List.of(destination));
      if (move) sources.stream().map(Path::getParent).filter(Objects::nonNull).distinct().forEach(refreshed::add);
      LocalFileSystem.getInstance().refreshNioFiles(refreshed, true, false, null);
      var root = side.getRoot();
      if (root != null && side.isShowing()) side.load(root);
    }
    return changed;
  }

  /** Destination names that a transfer would collide with, including two sources with the same name. */
  private static List<String> clashes(List<Path> sources, Path destination) {
    var seen = new HashSet<Path>();
    var clashes = new ArrayList<String>();
    for (Path source : sources) {
      Path name = source.getFileName();
      if (name != null && (!seen.add(name) || Files.exists(destination.resolve(name), LinkOption.NOFOLLOW_LINKS))) clashes.add(name.toString());
    }
    return clashes;
  }

  static void copyInto(List<Path> sources, Path destination) throws IOException {
    copyInto(sources, destination, false);
  }

  static void copyInto(List<Path> sources, Path destination, boolean number) throws IOException {
    List<Path> topLevel = TreeDelete.topLevel(sources);
    if (topLevel.isEmpty()) return;
    Path target = destination.toRealPath();
    var names = new LinkedHashMap<Path, Path>();
    var taken = new HashSet<Path>();
    for (Path source : topLevel) {
      Path name = source.getFileName();
      if (name == null || !Files.exists(source, LinkOption.NOFOLLOW_LINKS)) throw new NoSuchFileException(source.toString());
      if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) && target.startsWith(source.toRealPath()))
        throw new IOException("폴더를 자기 자신이나 하위 폴더에 복사할 수 없습니다. " + source);
      if (taken.contains(name) || Files.exists(target.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
        if (!number) throw new FileAlreadyExistsException(target.resolve(name).toString(), null, "같은 이름의 파일 또는 폴더가 이미 있습니다.");
        name = freeName(name, taken, target);
      }
      taken.add(name);
      names.put(source, name);
    }
    // Publish each completed copy with a no-overwrite move. A cancellation never exposes a truncated destination file.
    Path staging = Files.createTempDirectory(target, ".lightedit-copy-");
    try {
      for (var entry : names.entrySet()) {
        ProgressManager.checkCanceled();
        copyEntry(entry.getKey(), staging.resolve(entry.getValue()));
      }
      ProgressManager.checkCanceled();
      for (Path name : names.values()) Files.move(staging.resolve(name), target.resolve(name));
    } finally {
      NioFiles.deleteRecursively(staging);
    }
  }

  /** Moves through the VFS in one command. A numbered name is applied in the source folder first, then the item moves. */
  static void moveInto(Project project, List<Path> sources, Path destination, boolean number) throws IOException {
    var fs = LocalFileSystem.getInstance();
    VirtualFile target = fs.refreshAndFindFileByNioFile(destination);
    if (target == null || !target.isDirectory()) throw new NoSuchFileException(destination.toString());
    Path real = destination.toRealPath();
    var moves = new LinkedHashMap<VirtualFile, String>();
    var taken = new HashSet<Path>();
    for (Path source : sources) {
      VirtualFile file = fs.refreshAndFindFileByNioFile(source);
      if (file == null) throw new NoSuchFileException(source.toString());
      if (file.isDirectory() && real.startsWith(source.toRealPath()))
        throw new IOException("폴더를 자기 자신이나 하위 폴더로 옮길 수 없습니다. " + source);
      Path name = source.getFileName();
      if (taken.contains(name) || Files.exists(destination.resolve(name), LinkOption.NOFOLLOW_LINKS)) {
        if (!number) throw new FileAlreadyExistsException(destination.resolve(name).toString(), null, "같은 이름의 파일 또는 폴더가 이미 있습니다.");
        name = freeName(name, taken, destination, source.getParent());
      }
      taken.add(name);
      moves.put(file, name.toString());
    }
    WriteCommandAction.writeCommandAction(project).withName("Move").run(() -> {
      for (var move : moves.entrySet()) {
        VirtualFile file = move.getKey();
        if (!file.getName().equals(move.getValue())) file.rename(TreeClipboard.class, move.getValue());
        file.move(TreeClipboard.class, target);
      }
    });
  }

  /** {@code name (1).ext}, {@code name (2).ext}, … free in every folder given and not yet chosen. */
  private static Path freeName(Path name, Set<Path> taken, Path... folders) {
    String full = name.toString();
    int dot = full.lastIndexOf('.');
    if (dot <= 0) dot = full.length();
    String base = full.substring(0, dot), ext = full.substring(dot);
    for (int i = 1; ; i++) {
      Path candidate = Path.of(base + " (" + i + ")" + ext);
      if (taken.contains(candidate)) continue;
      boolean free = true;
      for (Path folder : folders) if (Files.exists(folder.resolve(candidate), LinkOption.NOFOLLOW_LINKS)) free = false;
      if (free) return candidate;
    }
  }

  private static void copyEntry(Path source, Path destination) throws IOException {
    Files.walkFileTree(source, new SimpleFileVisitor<>() {
      @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
        ProgressManager.checkCanceled();
        // Windows junctions can be reported as directories even when FOLLOW_LINKS is off.
        if (attrs.isOther() && !dir.toRealPath().equals(dir.toRealPath(LinkOption.NOFOLLOW_LINKS)))
          throw new IOException("다른 디렉터리로 연결되는 경로입니다. " + dir);
        Files.createDirectory(destination.resolve(source.relativize(dir).toString()));
        return FileVisitResult.CONTINUE;
      }

      @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
        ProgressManager.checkCanceled();
        Files.copy(file, destination.resolve(source.relativize(file).toString()), LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES);
        return FileVisitResult.CONTINUE;
      }
    });
  }
}
