package org.lighteditfolder;

import com.intellij.ide.lightEdit.LightEditCompatible;
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.actionSystem.ex.ActionManagerEx;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.extensions.impl.ExtensionsAreaImpl;
import com.intellij.openapi.keymap.KeymapManager;
import com.intellij.openapi.keymap.KeymapUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindowEP;
import com.intellij.util.xml.dom.XmlElement;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.org.objectweb.asm.ClassReader;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.CancellationException;

/** A short-lived inventory for the Settings dialog. Class headers suffice for almost all lazy action stubs. */
final class FeatureCatalog {
  enum Kind {
    COMMAND("IDEA 명령"), PLUGIN("내장 플러그인"), TOOL("도구 창"), SETTING("설정 페이지"),
    EXTENSION("자동 기능·확장"), GROUP("메뉴 그룹"), DECLARATION("미등록 명령");
    final String label;
    Kind(String label) { this.label = label; }
    @Override public String toString() { return label; }
  }
  record Row(Kind kind, String id, String name, String provider, String status, String shortcut, boolean editable) {
    boolean pinnable() { return editable && !TreeFileActions.TREE_COMMANDS.contains(id); }
  }
  private static final String OUR_ID = "org.lighteditfolder";
  private final List<Row> rows = new ArrayList<>();
  private final Map<String, String> owners = new HashMap<>();
  private final Map<String, String> names = new HashMap<>();
  private final Set<String> declarations = new HashSet<>();
  private final Map<ClassLoader, Map<String, Integer>> hierarchies = new IdentityHashMap<>();
  private static final int COMPATIBLE = 1, WRAPPER = 2, UNKNOWN = 4;

  static List<Row> load(@Nullable Project project) { return new FeatureCatalog().collect(project); }

  private List<Row> collect(@Nullable Project project) {
    var manager = (ActionManagerEx)ActionManager.getInstance();
    var registry = new TreeSet<>(manager.getActionIdList(""));
    var plugins = PluginManagerCore.getPluginSet();
    var toolIds = new HashSet<String>();
    for (var w : ToolWindowEP.EP_NAME.getExtensionList()) {
      var provider = w.getPluginDescriptor();
      toolIds.add(provider.getPluginId() + "/" + w.id);
      row(Kind.TOOL, w.id, w.id, provider.getName(), "등록됨 · 창별 연결 필요");
    }
    for (var p : plugins.allPlugins) {
      checkCancelled();
      String id = p.getPluginId().getIdString();
      names.put(id, p.getName());
      boolean loaded = plugins.isPluginEnabled(p.getPluginId());
      if (loaded) for (String a : manager.getPluginActions(p.getPluginId())) owners.put(a, id);
      if (!p.isBundled() && !OUR_ID.equals(id)) continue;
      if (p.isBundled()) row(Kind.PLUGIN, id, p.getName(), p.getVersion(),
        PluginManagerCore.isDisabled(p.getPluginId()) ? "플러그인 해제" : loaded ? "로드됨" : "미로드 · 의존성/환경");
      inspectDescriptor(p, p.getName(), registry, toolIds);
      for (var module : p.getContentModules()) inspectDescriptor(module, p.getName(), registry, toolIds);
    }
    var keymap = KeymapManager.getInstance().getActiveKeymap();
    for (String id : registry) {
      checkCancelled();
      var action = manager.getActionOrStub(id);
      if (action == null) continue;
      String owner = action instanceof ActionStubBase stub ? stub.getPlugin().getPluginId().getIdString() : owners.getOrDefault(id, "com.intellij");
      String provider = names.getOrDefault(owner, owner);
      String name = action.getTemplatePresentation().getText();
      boolean group = manager.isGroup(id);
      if (group) { row(Kind.GROUP, id, name, provider, "메뉴 그룹"); continue; }
      String status;
      if (FolderFeatures.protectedAction(id)) status = "설정 열기 · 항상 사용";
      else if (id.equals("LightFolder.FindInFolder") || id.equals("LightFolder.ReplaceInFolder") || id.equals("LightFolder.GotoFile") || id.equals("LightFolder.FolderTree"))
        status = "폴더 기능에서 관리";
      else if (TreeFileActions.TREE_COMMANDS.contains(id)) status = "폴더 트리에서 사용";
      else status = compatibility(manager, action, id);
      String keys = String.join(" / ", Arrays.stream(keymap.getShortcuts(id)).map(KeymapUtil::getShortcutText).toList());
      rows.add(new Row(Kind.COMMAND, id, title(name, id), provider, status, keys, status.equals("호환") || TreeFileActions.TREE_COMMANDS.contains(id)));
    }
    addExtensions((ExtensionsAreaImpl)ApplicationManager.getApplication().getExtensionArea(), "애플리케이션");
    if (project != null && !project.isDisposed()) addExtensions((ExtensionsAreaImpl)project.getExtensionArea(), "프로젝트");
    rows.sort(Comparator.comparing(Row::name, String.CASE_INSENSITIVE_ORDER).thenComparing(Row::id));
    return List.copyOf(rows);
  }

  private void inspectDescriptor(IdeaPluginDescriptorImpl descriptor, String provider, Set<String> registered, Set<String> toolIds) {
    var actions = descriptor.getActions();
    if (actions != null) for (var action : actions) {
      if (action.element != null) inspectAction(action.element, provider, registered);
    }
    var extensions = descriptor.getExtensions();
    if (extensions == null) return;
    for (var ext : extensions.getOrDefault("com.intellij.toolWindow", List.of())) {
      if (ext.element == null) continue;
      String id = ext.element.getAttributeValue("id");
      if (id != null && toolIds.add(descriptor.getPluginId() + "/" + id)) row(Kind.TOOL, id, id, provider, "배포 선언 · 현재 미등록");
    }
  }

  private void inspectAction(XmlElement xml, String provider, Set<String> registered) {
    if (!xml.name.equals("action") && !xml.name.equals("group")) return;
    String id = xml.getAttributeValue("id");
    if (id != null && !registered.contains(id) && declarations.add(provider + "/" + id))
      row(Kind.DECLARATION, id, xml.getAttributeValue("text"), provider, "배포 선언 · 현재 미등록");
    for (var child : xml.children) inspectAction(child, provider, registered);
  }

  private String compatibility(ActionManager manager, AnAction action, String id) {
    try {
      if (action instanceof ActionStub stub) {
        var loader = stub.getPlugin().getPluginClassLoader();
        int flags = flags(loader, stub.getClassName().replace('.', '/'));
        if ((flags & (WRAPPER | UNKNOWN)) == 0) return (flags & COMPATIBLE) != 0 ? "호환" : "LightEdit 기본 실행 제한";
        if ((flags & WRAPPER) == 0 && (flags & COMPATIBLE) == 0) {
          Class<?> type = Class.forName(stub.getClassName(), false, loader);
          if (!AnActionWrapper.class.isAssignableFrom(type)) return LightEditCompatible.class.isAssignableFrom(type) ? "호환" : "LightEdit 기본 실행 제한";
        }
        action = manager.getAction(id);
      }
      return action != null && FolderIdeMenus.compatible(action) ? "호환" : "LightEdit 기본 실행 제한";
    } catch (ClassNotFoundException | LinkageError ex) { return "호환 여부 미확인"; }
  }

  private int flags(ClassLoader loader, String type) {
    if (type == null || type.startsWith("java/") || type.equals("com/intellij/openapi/actionSystem/AnAction")) return 0;
    if (type.equals("com/intellij/ide/lightEdit/LightEditCompatible")) return COMPATIBLE;
    if (type.equals("com/intellij/openapi/actionSystem/AnActionWrapper")) return WRAPPER;
    var cache = hierarchies.computeIfAbsent(loader, unused -> new HashMap<>());
    Integer cached = cache.get(type);
    if (cached != null) return cached;
    int result = UNKNOWN;
    try (var stream = loader.getResourceAsStream(type + ".class")) {
      if (stream != null) {
        var header = new ClassReader(stream);
        result = flags(loader, header.getSuperName());
        for (String parent : header.getInterfaces()) result |= flags(loader, parent);
      }
    } catch (IOException ignored) { /* Resolve incomplete hierarchies from the defining loader. */ }
    cache.put(type, result);
    return result;
  }

  private void addExtensions(ExtensionsAreaImpl area, String scope) {
    area.processExtensionPoints(ep -> {
      checkCancelled();
      var counts = new HashMap<String, Integer>();
      for (var adapter : ep.getSortedAdapters()) counts.merge(adapter.pluginDescriptor.getPluginId().getIdString(), 1, Integer::sum);
      counts.forEach((id, n) -> row(Kind.EXTENSION, ep.name, ep.name, names.getOrDefault(id, id), scope + " · 등록 " + n + "개"));
      return kotlin.Unit.INSTANCE;
    });
  }

  private void row(Kind kind, String id, String name, String provider, String status) {
    rows.add(new Row(kind, id, title(name, id), provider, status, "", false));
  }
  private static String title(String name, String id) { return name == null || name.isBlank() ? id : name; }
  private static void checkCancelled() { if (Thread.currentThread().isInterrupted()) throw new CancellationException(); }
}
