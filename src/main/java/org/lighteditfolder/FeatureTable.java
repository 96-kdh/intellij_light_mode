package org.lighteditfolder;

import com.intellij.ide.DataManager;
import com.intellij.ide.actions.ShowSettingsUtilImpl;
import com.intellij.ide.lightEdit.LightEditService;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.project.Project;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.components.*;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;

final class FeatureTable extends JPanel {
  private final JComboBox<FeatureCatalog.Kind> kind = new JComboBox<>(FeatureCatalog.Kind.values());
  private final JComboBox<String> filter = new JComboBox<>(new String[]{"호환 명령", "꺼 둔 명령", "메뉴에 고정", "제한·관리 항목", "전체 명령"});
  private final JBTextField query = new JBTextField();
  private final JLabel status = new JLabel(" ");
  private final JButton manage = new JButton();
  private final JButton reload = new JButton("새로고침");
  private final Model model = new Model();
  private final JBTable table = new JBTable(model);
  private final BiConsumer<String, String> selectPage;
  private final Set<String> disabled = new HashSet<>(), pinned = new HashSet<>();
  private List<FeatureCatalog.Row> all = List.of(), visible = List.of(), pages;
  private Future<?> worker;
  private boolean closed, ready;

  FeatureTable(BiConsumer<String, String> selectPage) {
    super(new BorderLayout(0, JBUI.scale(6)));
    this.selectPage = selectPage;
    setBorder(JBUI.Borders.empty(8));
    var controls = new JPanel(new BorderLayout(6, 0));
    var selectors = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
    selectors.add(kind); selectors.add(filter); controls.add(selectors, BorderLayout.WEST);
    query.getEmptyText().setText("이름, ID, 단축키, 플러그인 검색");
    query.getAccessibleContext().setAccessibleName("기능 검색");
    controls.add(query);
    add(controls, BorderLayout.NORTH);
    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    table.setShowGrid(false);
    table.setAutoCreateRowSorter(false);
    table.putClientProperty("terminateEditOnFocusLost", true);
    var empty = new DefaultTableCellRenderer();
    var check = table.getDefaultRenderer(Boolean.class);
    table.setDefaultRenderer(Boolean.class, (t, value, selected, focus, row, col) -> value == null
      ? empty.getTableCellRendererComponent(t, "—", selected, focus, row, col)
      : check.getTableCellRendererComponent(t, value, selected, focus, row, col));
    int[] widths = {43, 43, 185, 190, 115, 125, 185};
    for (int i = 0; i < widths.length; i++) {
      var column = table.getColumnModel().getColumn(i);
      column.setPreferredWidth(JBUI.scale(widths[i]));
      if (i < 2) column.setMaxWidth(JBUI.scale(53));
    }
    add(new JBScrollPane(table));
    var footer = new JPanel(new BorderLayout(6, 0));
    var buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING, 4, 0));
    buttons.add(reload); buttons.add(manage);
    footer.add(status); footer.add(buttons, BorderLayout.LINE_END); add(footer, BorderLayout.SOUTH);
    reload.addActionListener(e -> {
      ready = false; pages = null;
      if (kind.getSelectedItem() == FeatureCatalog.Kind.SETTING) loadPages();
      load();
    });
    manage.addActionListener(e -> manage());
    kind.addActionListener(e -> { if (kind.getSelectedItem() == FeatureCatalog.Kind.SETTING && pages == null) loadPages(); refresh(); });
    filter.addActionListener(e -> refresh());
    query.getDocument().addDocumentListener(new DocumentAdapter() {
      @Override protected void textChanged(DocumentEvent e) { refresh(); }
    });
    table.getSelectionModel().addListSelectionListener(e -> updateButton());
    refresh();
  }

  private Project project() {
    Project p = CommonDataKeys.PROJECT.getData(DataManager.getInstance().getDataContext(this));
    return p != null ? p : LightEditService.getInstance().getProject();
  }

  void load() {
    if (ready || worker != null || closed) return;
    Project project = project();
    var app = ApplicationManager.getApplication();
    status.setText("설치된 IDEA의 기능을 읽는 중…");
    reload.setEnabled(false);
    worker = app.executeOnPooledThread(() -> {
      try {
        var rows = FeatureCatalog.load(project);
        app.invokeLater(() -> {
          if (!closed) { all = rows; worker = null; ready = true; reload.setEnabled(true); refresh(); }
        }, ModalityState.any());
      } catch (CancellationException ignored) { /* Settings closed. */ }
      catch (RuntimeException | LinkageError e) {
        Logger.getInstance(FeatureTable.class).warn("LightEdit feature catalog", e);
        app.invokeLater(() -> {
          if (!closed) { status.setText("목록을 읽지 못했습니다. 새로고침으로 다시 시도하세요."); worker = null; reload.setEnabled(true); }
        }, ModalityState.any());
      }
    });
  }

  private void loadPages() {
    var result = new ArrayList<FeatureCatalog.Row>();
    for (var group : ShowSettingsUtilImpl.getConfigurableGroups(project(), true))
      for (var child : group.getConfigurables()) page(child, "", result);
    pages = List.copyOf(result);
  }

  private static void page(Configurable c, String parent, List<FeatureCatalog.Row> rows) {
    String name = Objects.toString(c.getDisplayName(), "");
    String path = parent.isEmpty() ? name : parent + " › " + name;
    String id = c instanceof SearchableConfigurable s ? s.getId() : "";
    rows.add(new FeatureCatalog.Row(FeatureCatalog.Kind.SETTING, id, name, parent, "기본 Settings", "", false));
    if (c instanceof Configurable.Composite group) for (var child : group.getConfigurables()) page(child, path, rows);
  }

  private void manage() {
    int index = table.getSelectedRow();
    if (index < 0) return;
    var row = visible.get(index);
    if (row.kind() == FeatureCatalog.Kind.PLUGIN) selectPage.accept("preferences.pluginManager", row.name());
    else if (row.kind() == FeatureCatalog.Kind.SETTING && !row.id().isEmpty()) selectPage.accept(row.id(), null);
  }

  private void updateButton() {
    boolean plugins = kind.getSelectedItem() == FeatureCatalog.Kind.PLUGIN;
    manage.setVisible(plugins || kind.getSelectedItem() == FeatureCatalog.Kind.SETTING);
    manage.setText(plugins ? "Plugins에서 활성화·비활성화…" : "선택한 설정 열기…");
    int row = table.getSelectedRow();
    manage.setEnabled(row >= 0 && row < visible.size() && (plugins || !visible.get(row).id().isEmpty()));
  }

  private void refresh() {
    if (closed) return;
    var category = (FeatureCatalog.Kind)kind.getSelectedItem();
    boolean commands = category == FeatureCatalog.Kind.COMMAND;
    filter.setVisible(commands);
    String needle = query.getText().strip().toLowerCase(Locale.ROOT);
    var source = category == FeatureCatalog.Kind.SETTING && pages != null ? pages : all;
    var found = new ArrayList<FeatureCatalog.Row>();
    for (var row : source) {
      if (row.kind() != category || commands && !matchesFilter(row)) continue;
      if (!needle.isEmpty() && !(row.name() + " " + row.id() + " " + row.provider() + " " + row.shortcut() + " " + row.status())
        .toLowerCase(Locale.ROOT).contains(needle)) continue;
      found.add(row);
    }
    visible = found;
    model.fireTableDataChanged();
    if (ready || category == FeatureCatalog.Kind.SETTING)
      status.setText(found.size() + "개" + (commands ? "   ·   고정한 명령은 IDE Menus → 고정한 명령에서 열 수 있습니다." : ""));
    updateButton();
  }

  private boolean matchesFilter(FeatureCatalog.Row row) {
    return switch (filter.getSelectedIndex()) {
      case 0 -> row.editable();
      case 1 -> row.editable() && disabled.contains(row.id());
      case 2 -> row.pinnable() && pinned.contains(row.id());
      case 3 -> !row.editable();
      default -> true;
    };
  }

  Set<String> disabled() { return disabled; }
  Set<String> pinned() { return pinned; }
  void reset(FolderFeatures.Options options) {
    disabled.clear(); disabled.addAll(options.disabledActions());
    pinned.clear(); pinned.addAll(options.pinnedActions());
    refresh();
  }
  void close() { closed = true; if (worker != null) worker.cancel(true); }

  private final class Model extends AbstractTableModel {
    private final String[] titles = {"사용", "고정", "이름", "ID", "단축키", "제공자 / 경로", "상태"};
    @Override public int getRowCount() { return visible == null ? 0 : visible.size(); }
    @Override public int getColumnCount() { return titles.length; }
    @Override public String getColumnName(int column) { return titles[column]; }
    @Override public Class<?> getColumnClass(int col) { return col < 2 ? Boolean.class : String.class; }
    @Override public boolean isCellEditable(int row, int col) {
      var item = visible.get(row);
      return col == 0 && item.editable() || col == 1 && item.pinnable() && !disabled.contains(item.id());
    }
    @Override public Object getValueAt(int row, int col) {
      var item = visible.get(row);
      return switch (col) {
        case 0 -> item.editable() ? !disabled.contains(item.id()) : null;
        case 1 -> item.pinnable() ? pinned.contains(item.id()) : null;
        case 2 -> item.name(); case 3 -> item.id(); case 4 -> item.shortcut(); case 5 -> item.provider();
        default -> item.status();
      };
    }
    @Override public void setValueAt(Object value, int row, int col) {
      if (!isCellEditable(row, col) || !(value instanceof Boolean on)) return;
      String id = visible.get(row).id();
      Set<String> set = col == 0 ? disabled : pinned;
      if (col == 0 ? !on : on) set.add(id); else set.remove(id);
      refresh();
    }
  }
}
