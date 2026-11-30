package org.lighteditfolder;

import com.intellij.find.FindModel;
import com.intellij.find.impl.FindInProjectUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.Condition;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.awt.Component;
import java.nio.file.Path;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

final class FolderSearchOptions extends DialogWrapper {
  record Query(FindModel model, Condition<CharSequence> mask) {}

  private final JBTextField query = new JBTextField(32);
  private final JBTextField mask = new JBTextField();
  private final JBCheckBox regex = new JBCheckBox("정규식");
  private final JBCheckBox matchCase = new JBCheckBox("대소문자 구분");
  private final JBCheckBox words = new JBCheckBox("단어 단위");
  private final Path root;

  FolderSearchOptions(Project project, @Nullable Component parent, Path root, @Nullable String initial) {
    super(project, parent, false, IdeModalityType.IDE);
    this.root = root;
    setTitle("폴더에서 찾기");
    setOKButtonText("찾기");
    query.setText(initial);
    query.selectAll();
    mask.getEmptyText().setText("예: *.md, *.txt");
    init();
  }

  @Override protected JComponent createCenterPanel() {
    var flags = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEADING, 4, 0));
    flags.add(matchCase); flags.add(words); flags.add(regex);
    return FormBuilder.createFormBuilder().addLabeledComponent("폴더", new JLabel(root.toString()))
      .addLabeledComponent("찾을 텍스트", query).addComponent(flags)
      .addLabeledComponent("파일 필터", mask).getPanel();
  }

  @Override public JComponent getPreferredFocusedComponent() { return query; }

  @Override protected @Nullable ValidationInfo doValidate() {
    if (query.getText().isEmpty()) return new ValidationInfo("찾을 텍스트를 입력하세요.", query);
    if (regex.isSelected()) {
      try { Pattern.compile(query.getText()); }
      catch (PatternSyntaxException ex) { return new ValidationInfo(ex.getDescription(), query); }
    }
    try { fileMask(); }
    catch (PatternSyntaxException ex) { return new ValidationInfo(ex.getDescription(), mask); }
    return null;
  }

  private Condition<CharSequence> fileMask() {
    return mask.getText().isBlank() ? name -> true : FindInProjectUtil.createFileMaskCondition(mask.getText().trim());
  }

  Query selection() {
    var model = new FindModel();
    model.setStringToFind(query.getText());
    model.setRegularExpressions(regex.isSelected());
    model.setCaseSensitive(matchCase.isSelected());
    model.setWholeWordsOnly(words.isSelected());
    return new Query(model, fileMask());
  }
}
