package org.lighteditfolder;

import com.intellij.codeInsight.completion.CompletionContributor;
import com.intellij.codeInsight.completion.CompletionParameters;
import com.intellij.codeInsight.completion.CompletionResultSet;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.lookup.AutoCompletionPolicy;
import com.intellij.codeInsight.lookup.LookupElementBuilder;
import com.intellij.ide.lightEdit.LightEdit;
import com.intellij.openapi.editor.EditorKind;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbAware;
import org.jetbrains.annotations.NotNull;
import org.lighteditfolder.FolderFileTypes.Kind;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Manual Basic Completion in LightEdit's plain-text and TextMate editors. No index or document cache. */
public final class WordCompletion extends CompletionContributor implements DumbAware {
  private static final int MAX_CHARS = 128 * 1024;
  private static final int MAX_ITEMS = 100;
  private static final int MAX_WORD = 96;
  private static final String JS = "async await break case catch class const continue debugger default delete do else "
    + "export extends false finally for from function get if import in instanceof let new null of return set static "
    + "super switch this throw true try typeof undefined var void while yield";
  private static final String[] JAVASCRIPT = JS.split(" ");
  private static final String[] TYPESCRIPT = (JS + " abstract any as asserts boolean declare enum implements infer "
    + "interface is keyof module namespace never number object override private protected public readonly satisfies "
    + "string symbol type unknown").split(" ");
  private static final String[] PYTHON = ("False None True and as assert async await break case class continue def "
    + "del elif else except finally for from global if import in is lambda match nonlocal not or pass raise "
    + "return try while with yield").split(" ");
  private static final Pattern ENV_KEY = Pattern.compile("(?m)^[ \\t]*(?:export[ \\t]+)?([A-Za-z_][A-Za-z_0-9]*)[ \\t]*=");

  @Override public void fillCompletionVariants(@NotNull CompletionParameters parameters, @NotNull CompletionResultSet result) {
    var editor = parameters.getEditor();
    if (parameters.getCompletionType() != CompletionType.BASIC || !LightEdit.owns(editor.getProject())
        || editor.getEditorKind() != EditorKind.MAIN_EDITOR || editor.isViewer() || !FolderFeatures.options().wordCompletion()) return;
    var file = parameters.getOriginalFile();
    var language = file.getLanguage().getID();
    if (!language.equals("TEXT") && !language.equals("textmate")) return;
    var kind = FolderFileTypes.kind(file.getName());
    var keywords = switch (kind) {
      case JS, JSX -> JAVASCRIPT;
      case TS, TSX -> TYPESCRIPT;
      case PYTHON -> PYTHON;
      case null, default -> null;
    };
    if (kind != Kind.ENV && (keywords == null || parameters.isAutoPopup())) return;

    // The generic word contributor would also offer dotenv values and words from comments.
    result.stopHere();
    if (parameters.isAutoPopup()) return;
    var text = editor.getDocument().getImmutableCharSequence();
    int offset = parameters.getOffset();
    if (offset > text.length()) return;
    int start = offset;
    boolean dollar = kind != Kind.PYTHON && kind != Kind.ENV;
    while (start > 0 && part(text.charAt(start - 1), dollar)) {
      start--;
      if (offset - start > MAX_WORD) return;
    }
    String prefix = text.subSequence(start, offset).toString();
    var items = new LinkedHashMap<String, String>();
    if (kind == Kind.ENV) {
      envKeys(text, prefix, items);
    } else {
      for (var keyword : keywords) add(items, prefix, keyword, "키워드");
      words(text, offset, dollar, prefix, items);
    }
    var matching = result.withPrefixMatcher(prefix).caseInsensitive();
    for (var item : items.entrySet()) {
      var element = LookupElementBuilder.create(item.getKey()).withTypeText(item.getValue(), true);
      matching.addElement(AutoCompletionPolicy.NEVER_AUTOCOMPLETE.applyPolicy(element));
    }
  }

  private static boolean part(char c, boolean dollar) {
    return (dollar || c != '$') && Character.isJavaIdentifierPart(c);
  }

  private static void add(Map<String, String> items, String prefix, String word, String label) {
    if (!word.equals(prefix) && word.regionMatches(true, 0, prefix, 0, prefix.length()))
      items.putIfAbsent(word, label);
  }

  private static void words(CharSequence text, int offset, boolean dollar, String prefix, Map<String, String> items) {
    // Search from the caret outwards. Common prefixes should not crowd out nearby declarations.
    int left = offset - prefix.length(), right = offset;
    int from = Math.max(0, Math.min(offset - MAX_CHARS / 2, text.length() - MAX_CHARS));
    int end = Math.min(text.length(), from + MAX_CHARS);
    while (right < end && part(text.charAt(right), dollar)) right++;
    while ((left > from || right < end) && items.size() < MAX_ITEMS) {
      ProgressManager.checkCanceled();
      int first, last;
      if (left > from && (right == end || offset - left <= right - offset)) {
        while (left > from && !part(text.charAt(left - 1), dollar)) left--;
        last = left;
        while (left > from && part(text.charAt(left - 1), dollar)) left--;
        first = left;
      } else {
        while (right < end && !part(text.charAt(right), dollar)) right++;
        first = right;
        while (right < end && part(text.charAt(right), dollar)) right++;
        last = right;
      }
      if (last == first || last - first > MAX_WORD || last - first < prefix.length()
          || !Character.isJavaIdentifierStart(text.charAt(first)) || (first == from && from > 0)
          || (last == end && end < text.length())) continue;
      if (!prefix.isEmpty() && Character.toLowerCase(text.charAt(first)) != Character.toLowerCase(prefix.charAt(0))) continue;
      add(items, prefix, text.subSequence(first, last).toString(), "현재 파일");
    }
  }

  private static void envKeys(CharSequence text, String prefix, Map<String, String> items) {
    // Start at the beginning so that a line inside a quoted, multiline value is never treated as a key.
    int end = Math.min(text.length(), MAX_CHARS);
    var key = ENV_KEY.matcher(text.subSequence(0, end));
    int i = 0;
    while (i < end && items.size() < MAX_ITEMS && key.find(i)) {
      ProgressManager.checkCanceled();
      if (key.end(1) - key.start(1) <= MAX_WORD) add(items, prefix, key.group(1), "환경 변수");
      i = key.end();
      while (i < end && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i++;
      if (i == end) break;
      char quote = text.charAt(i);
      if (quote == '"' || quote == '\'' || quote == '`') {
        i++;
        while (i < end) {
          char c = text.charAt(i++);
          if (c == quote) break;
          if (c == '\\' && i < end) i++;
        }
      }
      while (i < end && text.charAt(i++) != '\n') {}
    }
  }
}
