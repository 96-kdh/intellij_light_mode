package org.lighteditfolder;

import com.intellij.ide.DataManager;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.options.ex.Settings;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.io.IOException;

public final class FolderConfigurable implements SearchableConfigurable, Configurable.NoScroll {
  static final String ID = "org.lighteditfolder.settings";
  private JPanel panel;
  private JComboBox<String> search, files;
  private JCheckBox tree, changes, git, restricted, quickStart, wordCompletion;
  private JComboBox<FolderPreset.Value> preset;
  private FolderPreset.Value savedPreset;
  private FeatureTable inventory;

  @Override public @NotNull String getId() { return ID; }
  @Override public String getDisplayName() { return "LightEdit Folder"; }

  @Override public JComponent createComponent() {
    if (panel != null) return panel;
    panel = new JPanel(new BorderLayout());
    var tabs = new JBTabbedPane();
    search = new JComboBox<>(new String[]{"IDEA 기본 검색", "빠른 텍스트 검색", "옵션 검색 (정규식·단어·파일 필터)", "사용 안 함"});
    files = new JComboBox<>(new String[]{"파일 이름과 경로", "파일 이름만", "사용 안 함"});
    tree = new JBCheckBox("폴더 트리 (Alt+1)");
    wordCompletion = new JBCheckBox("현재 파일의 단어와 키워드 완성 (Ctrl+Space)");
    wordCompletion.setToolTipText("지원 파일에서 LightEdit의 제안을 사용합니다. 끄면 IDEA 기본 완성으로 돌아갑니다.");
    changes = new JBCheckBox("Git 변경 목록과 diff (Alt+0)");
    git = new JBCheckBox("Git 브랜치와 파일 상태 색상");
    restricted = new JBCheckBox("IDE Menus에 제한된 명령도 회색으로 표시");
    changes.setEnabled(FolderWindows.shared()); git.setEnabled(FolderWindows.shared());
    var form = FormBuilder.createFormBuilder()
      .addLabeledComponent("폴더에서 찾기 (Ctrl+Shift+F)", search)
      .addComponent(new JLabel("폴더에서 바꾸기(Ctrl+Shift+R)는 IDEA 기본 창을 사용합니다. ‘사용 안 함’은 둘 다 끕니다."))
      .addLabeledComponent("파일로 이동 (Ctrl+Shift+N)", files)
      .addComponent(wordCompletion)
      .addVerticalGap(8).addComponent(tree).addComponent(changes).addComponent(git).addComponent(restricted);
    if (FolderPreset.available()) {
      quickStart = new JBCheckBox("빠른 시작 사용 (폴더를 선택한 뒤 IDEA 시작)");
      form.addVerticalGap(10).addLabeledComponent("LE 아이콘 시작 화면", quickStart)
        .addComponent(new JLabel("기본은 IDEA Welcome입니다. 이 선택은 다음에 LE 아이콘을 열 때 적용됩니다."));
      preset = new JComboBox<>(FolderPreset.Value.values());
      form.addVerticalGap(10).addLabeledComponent("Windows 실행 프리셋", preset)
        .addComponent(new JLabel("Light는 Ultimate 모듈을 끕니다. 프리셋은 모든 창을 닫고 LE 아이콘으로 열 때 적용됩니다."));
    }
    var links = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 0));
    var plugins = new JButton("내장 플러그인 관리…");
    plugins.addActionListener(e -> selectPage("preferences.pluginManager", null));
    var keymap = new JButton("기본 키맵 열기…");
    keymap.addActionListener(e -> selectPage("preferences.keymap", null));
    links.add(plugins); links.add(keymap);
    form.addVerticalGap(10).addComponent(links).addComponentFillVertically(new JPanel(), 0);
    var features = form.getPanel();
    features.setBorder(JBUI.Borders.empty(8));
    tabs.addTab("폴더 기능", new com.intellij.ui.components.JBScrollPane(features));
    inventory = new FeatureTable(this::selectPage);
    tabs.addTab("IDEA 기능 목록", inventory);
    tabs.addChangeListener(e -> { if (tabs.getSelectedComponent() == inventory) inventory.load(); });
    panel.add(tabs);
    reset();
    return panel;
  }

  private void selectPage(String id, String searchText) {
    var context = DataManager.getInstance().getDataContext(panel);
    Settings settings = Settings.KEY.getData(context);
    if (settings != null) {
      var target = settings.find(id);
      if (target != null) { settings.select(target, searchText); return; }
    }
    com.intellij.openapi.options.ShowSettingsUtil.getInstance().showSettingsDialog(
      com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT.getData(context),
      c -> c instanceof SearchableConfigurable s && id.equals(s.getId()), null);
  }

  private FolderFeatures.Options values() {
    return new FolderFeatures.Options(FolderFeatures.Search.values()[search.getSelectedIndex()],
      FolderFeatures.Files.values()[files.getSelectedIndex()], tree.isSelected(), changes.isSelected(), git.isSelected(),
      restricted.isSelected(), wordCompletion.isSelected(), inventory.disabled(), inventory.pinned());
  }

  @Override public boolean isModified() {
    return panel != null && (!values().equals(FolderFeatures.options())
      || quickStart != null && quickStart.isSelected() != WindowsInstallation.quickStart()
      || preset != null && preset.isEnabled() && preset.getSelectedItem() != savedPreset);
  }

  @Override public void reset() {
    if (panel == null) return;
    var options = FolderFeatures.options();
    search.setSelectedIndex(options.search().ordinal()); files.setSelectedIndex(options.files().ordinal());
    tree.setSelected(options.tree()); changes.setSelected(options.changes()); git.setSelected(options.gitStatus());
    restricted.setSelected(options.showUnavailable());
    wordCompletion.setSelected(options.wordCompletion());
    inventory.reset(options);
    if (quickStart != null) quickStart.setSelected(WindowsInstallation.quickStart());
    if (preset != null) {
      try {
        savedPreset = FolderPreset.read();
        preset.setSelectedItem(savedPreset);
        preset.setEnabled(true);
      } catch (IOException e) { preset.setEnabled(false); preset.setToolTipText(e.getLocalizedMessage()); }
    }
  }

  @Override public void apply() throws ConfigurationException {
    if (panel == null) return;
    if (quickStart != null && quickStart.isSelected() != WindowsInstallation.quickStart()) {
      try { WindowsInstallation.setQuickStart(quickStart.isSelected()); }
      catch (IOException e) { throw new ConfigurationException("시작 화면 선택을 저장할 수 없습니다. " + e.getLocalizedMessage()); }
    }
    if (preset != null && preset.isEnabled() && preset.getSelectedItem() != savedPreset) {
      var requested = (FolderPreset.Value)preset.getSelectedItem();
      try { FolderPreset.request(requested); savedPreset = requested; }
      catch (IOException e) { throw new ConfigurationException("실행 프리셋을 저장할 수 없습니다. " + e.getLocalizedMessage()); }
    }
    FolderFeatures.get().set(values());
  }

  @Override public void disposeUIResources() {
    if (inventory != null) inventory.close();
    inventory = null; panel = null; preset = null; quickStart = null;
    search = null; files = null; tree = null; changes = null; git = null; restricted = null;
    wordCompletion = null;
  }
}
