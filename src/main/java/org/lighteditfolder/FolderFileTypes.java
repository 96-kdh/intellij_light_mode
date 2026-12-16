package org.lighteditfolder;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeRegistry;
import com.intellij.openapi.fileTypes.FileTypes;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileUtil;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.Locale;

/** File lists have names only. Keep VFS lookups and syntax detection out of the renderers. */
final class FolderFileTypes {
  private FolderFileTypes() {}

  private enum Kind {
    JS("JavaScript", AllIcons.FileTypes.JavaScript),
    JSX("JavaScript (JSX)", svg("jsx")),
    TS("TypeScript", svg("typescript")),
    TSX("TypeScript (TSX)", svg("tsx")),
    PYTHON("Python", svg("python")),
    ENV("Dotenv", svg("env")),
    JSON("JSON", AllIcons.FileTypes.Json),
    HTML("HTML", AllIcons.FileTypes.Html),
    CSS("CSS", AllIcons.FileTypes.Css),
    SCSS("SCSS", svg("scss")),
    VUE("Vue", svg("vue")),
    MARKDOWN("Markdown", svg("markdown")),
    YAML("YAML", AllIcons.FileTypes.Yaml),
    SQL("SQL", svg("sql")),
    DOCKER("Dockerfile", svg("dockerfile")),
    IGNORE(".gitignore", AllIcons.FileTypes.Gitignore);

    final String label;
    final Icon icon;

    Kind(String label, Icon icon) {
      this.label = label;
      this.icon = icon;
    }
  }

  private static Icon svg(String name) {
    return IconLoader.getIcon("/icons/files/" + name + ".svg", FolderFileTypes.class);
  }

  private static @Nullable Kind kind(String name) {
    String lower = name.toLowerCase(Locale.ROOT);
    if (lower.startsWith(".env.") || lower.endsWith(".env")) return Kind.ENV;
    if (lower.equals("dockerfile") || lower.startsWith("dockerfile.")) return Kind.DOCKER;
    if (lower.equals(".gitignore")) return Kind.IGNORE;
    int dot = lower.lastIndexOf('.');
    if (dot < 0) return null;
    return switch (lower.substring(dot + 1)) {
      case "js", "mjs", "cjs", "es6" -> Kind.JS;
      case "jsx" -> Kind.JSX;
      case "ts", "mts", "cts" -> Kind.TS;
      case "tsx" -> Kind.TSX;
      case "py", "pyi", "pyw" -> Kind.PYTHON;
      case "json", "jsonc" -> Kind.JSON;
      case "html", "htm" -> Kind.HTML;
      case "css" -> Kind.CSS;
      case "scss" -> Kind.SCSS;
      case "vue" -> Kind.VUE;
      case "md", "markdown" -> Kind.MARKDOWN;
      case "yaml", "yml" -> Kind.YAML;
      case "sql" -> Kind.SQL;
      case "dockerfile" -> Kind.DOCKER;
      default -> null;
    };
  }

  private static FileType byName(String name) {
    return FileTypeRegistry.getInstance().getFileTypeByFileName(name);
  }

  static Icon icon(String name) {
    return icon(name, byName(name));
  }

  static Icon icon(VirtualFile file) {
    return icon(file.getName(), file.getFileType());
  }

  private static Icon icon(String name, FileType type) {
    var nativeIcon = type.getIcon();
    if (nativeIcon != null && nativeIcon != AllIcons.FileTypes.Unknown && nativeIcon != AllIcons.FileTypes.Text
        && nativeIcon != AllIcons.FileTypes.Any_type && nativeIcon != AllIcons.FileTypes.Custom
        && type != FileTypes.UNKNOWN) return nativeIcon;
    var match = kind(name);
    return match == null ? AllIcons.FileTypes.Text : match.icon;
  }

  static String language(VirtualFile file) {
    FileType type = file.getFileType();
    if (type == FileTypes.UNKNOWN || type.getName().equals("textmate") ||
        (type == FileTypes.PLAIN_TEXT && byName(file.getName()) == FileTypes.UNKNOWN)) {
      var match = kind(file.getName());
      if (match != null) return match.label;
    }
    return type.getDisplayName();
  }

  /** IDEA replaces the highlighter asynchronously on load and rename, even between two plain-text names. */
  static void watchHighlighter(VirtualFile file, FileEditor fileEditor, Disposable lifetime) {
    if (!(fileEditor instanceof TextEditor text) || !(text.getEditor() instanceof EditorEx editor)) return;
    class Fallback implements PropertyChangeListener {
      private boolean applying;

      @Override public void propertyChange(PropertyChangeEvent event) {
        if (applying || !EditorEx.PROP_HIGHLIGHTER.equals(event.getPropertyName()) ||
            !file.isValid() || file.getFileType() != FileTypes.PLAIN_TEXT) return;
        ApplicationManager.getApplication().invokeLater(() -> {
          if (!editor.isDisposed() && editor.getHighlighter() == event.getNewValue()) apply();
        });
      }

      void apply() {
        if (!file.isValid() || file.getFileType() != FileTypes.PLAIN_TEXT || byName(file.getName()) != FileTypes.UNKNOWN
            || VirtualFileUtil.isTooLargeForIntellijSense(file)) return;
        String alias = grammarName(file.getName());
        if (alias == null) return;
        applying = true;
        try {
          editor.setHighlighter(EditorHighlighterFactory.getInstance()
            .createEditorHighlighter(editor.getColorsScheme(), alias, editor.getProject()));
        } finally { applying = false; }
      }
    }
    var handler = new Fallback();
    editor.addPropertyChangeListener(handler, lifetime);
    var project = editor.getProject();
    if (project != null && file.getFileType() == FileTypes.PLAIN_TEXT) {
      FileEditorManager.getInstance(project).runWhenLoaded(editor, handler::apply);
    }
  }

  /** Reuse IDEA's grammar for an equivalent filename without changing the user's associations. */
  private static @Nullable String grammarName(String name) {
    // 252 detects .env via TextMate but does not match .env.local and other filename patterns.
    return switch (kind(name)) {
      case ENV -> byName(".env") != FileTypes.UNKNOWN || FileTypeRegistry.getInstance().findFileTypeByName("textmate") != null
        ? ".env" : "file.properties";
      case DOCKER -> "Dockerfile";
      case VUE -> "file.html";
      case null, default -> null;
    };
  }
}
