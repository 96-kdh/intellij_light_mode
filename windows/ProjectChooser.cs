using System;
using System.Collections.Generic;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Windows.Forms;

internal sealed class ProjectChooser : Form {
    private static readonly Color Surface = Color.FromArgb(30, 31, 34);
    private static readonly Color Field = Color.FromArgb(43, 45, 48);
    private static readonly Color TextColor = Color.FromArgb(223, 225, 229);
    private static readonly Color Muted = Color.FromArgb(164, 168, 176);
    private static readonly Color[] TileColors = { Color.FromArgb(37,100,89), Color.FromArgb(95,73,133), Color.FromArgb(55,86,130), Color.FromArgb(125,80,55) };
    private readonly TextBox search = new TextBox();
    private readonly ListBox list = new ListBox();
    private readonly Label empty = new Label();
    private readonly Font projectFont;
    private readonly Font pathFont;
    private readonly List<RecentProject> recent;
    private readonly string home;
    internal string SelectedFolder { get; private set; }

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr SendMessage(IntPtr hwnd, int message, IntPtr option, string value);

    internal ProjectChooser(List<RecentProject> recent, string home) {
        this.recent = recent;
        this.home = home;
        Text = "Welcome to LightEdit";
        string icon = Path.Combine(InstallationSettings.App, "LightEdit-corner.ico");
        Icon = File.Exists(icon) ? new Icon(icon) : Icon.ExtractAssociatedIcon(Application.ExecutablePath);
        StartPosition = FormStartPosition.CenterScreen;
        AutoScaleMode = AutoScaleMode.Dpi;
        AutoScaleDimensions = new SizeF(96, 96);
        ClientSize = new Size(704, 515);
        MinimumSize = new Size(420, 320);
        BackColor = Surface;
        ForeColor = TextColor;
        Font = new Font("Segoe UI", 10F);
        projectFont = new Font(Font, FontStyle.Bold);
        pathFont = new Font(Font.FontFamily, 9F);
        KeyPreview = true;

        var layout = new TableLayoutPanel { Dock = DockStyle.Fill, Padding = new Padding(24,18,24,18), ColumnCount = 1, RowCount = 3 };
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 49));
        layout.RowStyles.Add(new RowStyle(SizeType.Absolute, 44));
        layout.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
        Controls.Add(layout);
        var header = new Panel { Dock = DockStyle.Fill, Margin = Padding.Empty };
        var title = new Label { Text = "Projects", AutoSize = true, Font = new Font(Font.FontFamily, 17F, FontStyle.Bold), Location = new Point(0, 0) };
        var open = new Button { Text = "Open…", AccessibleName = "Open a folder", Dock = DockStyle.Right, Width = 94,
            Height = 32, FlatStyle = FlatStyle.Flat, BackColor = Field, ForeColor = TextColor, TabIndex = 0 };
        open.FlatAppearance.BorderColor = Color.FromArgb(85, 89, 96);
        var buttonRow = new Panel { Dock = DockStyle.Right, Width = 94, Padding = new Padding(0, 1, 0, 14) };
        buttonRow.Controls.Add(open);
        header.Controls.Add(buttonRow);
        header.Controls.Add(title);
        layout.Controls.Add(header, 0, 0);

        var searchField = new Panel { Dock = DockStyle.Fill, BackColor = Field, Margin = new Padding(0,0,0,10), Padding = new Padding(10,7,10,0) };
        search.BorderStyle = BorderStyle.None;
        search.Dock = DockStyle.Top;
        search.ForeColor = TextColor;
        search.BackColor = Field;
        search.AccessibleName = "Search recent projects";
        search.HandleCreated += (s, e) => SendMessage(search.Handle, 0x1501, new IntPtr(1), "Search projects by name or path");
        searchField.Controls.Add(search);
        layout.Controls.Add(searchField, 0, 1);

        var body = new Panel { Dock = DockStyle.Fill, Margin = Padding.Empty };
        list.Dock = DockStyle.Fill;
        list.IntegralHeight = false;
        list.BorderStyle = BorderStyle.None;
        list.BackColor = Surface;
        list.ForeColor = TextColor;
        list.DrawMode = DrawMode.OwnerDrawFixed;
        list.ItemHeight = Font.Height * 3;
        list.AccessibleName = "Recent projects";
        list.DisplayMember = "AccessibleText";
        empty.TextAlign = ContentAlignment.MiddleCenter;
        empty.ForeColor = Muted;
        empty.Dock = DockStyle.Fill;
        body.Controls.Add(list);
        body.Controls.Add(empty);
        layout.Controls.Add(body, 0, 2);

        list.DrawItem += DrawProject;
        search.TextChanged += (s, e) => Filter();
        list.MouseDoubleClick += (s, e) => { if (list.IndexFromPoint(e.Location) >= 0) OpenSelected(); };
        open.Click += (s, e) => Browse();
        KeyDown += (s, e) => {
            if (e.KeyCode == Keys.Escape) { DialogResult = DialogResult.Cancel; }
            else if (e.Control && e.KeyCode == Keys.O) { Browse(); }
            else if (e.KeyCode == Keys.Enter && !open.Focused) { OpenSelected(); }
            else if (search.Focused && e.KeyCode == Keys.Down && list.Items.Count > 0) { list.Focus(); }
            else if (e.Control && e.KeyCode == Keys.F) { search.Focus(); search.SelectAll(); }
            else return;
            e.SuppressKeyPress = true;
        };
        Filter();
        Shown += (s, e) => search.Focus();
    }

    private void Filter() {
        string query = search.Text.Trim();
        list.BeginUpdate();
        try {
            list.Items.Clear();
            foreach (var p in recent.Where(p => p.Name.IndexOf(query, StringComparison.OrdinalIgnoreCase) >= 0 ||
                p.Folder.IndexOf(query, StringComparison.OrdinalIgnoreCase) >= 0)) list.Items.Add(p);
            if (list.Items.Count > 0) list.SelectedIndex = 0;
        } finally { list.EndUpdate(); }
        empty.Text = query.Length > 0 ? "No matching projects" : "No recent projects";
        bool hasResults = list.Items.Count > 0;
        empty.Visible = !hasResults;
        list.Visible = hasResults;
    }

    private void DrawProject(object sender, DrawItemEventArgs e) {
        if (e.Index < 0 || e.Index >= list.Items.Count) return;
        var p = (RecentProject)list.Items[e.Index];
        bool selected = (e.State & DrawItemState.Selected) != 0;
        using (var bg = new SolidBrush(selected ? Color.FromArgb(48, 68, 105) : Surface)) e.Graphics.FillRectangle(bg, e.Bounds);
        int h = e.Bounds.Height, tile = h * 3 / 5, left = e.Bounds.X + h / 6;
        var rect = new Rectangle(left, e.Bounds.Top + (h - tile) / 2, tile, tile);
        int hash = 0; foreach (char ch in p.Name) hash = unchecked(hash * 31 + ch);
        using (var badge = new SolidBrush(TileColors[(hash & Int32.MaxValue) % TileColors.Length])) e.Graphics.FillRectangle(badge, rect);
        string initials = System.Globalization.StringInfo.GetNextTextElement(p.Name).ToUpperInvariant();
        TextRenderer.DrawText(e.Graphics, initials, projectFont, rect, Color.White,
            TextFormatFlags.HorizontalCenter | TextFormatFlags.VerticalCenter | TextFormatFlags.NoPrefix);
        int x = rect.Right + h/5, available = Math.Max(1, e.Bounds.Right - x - h/6);
        var flags = TextFormatFlags.EndEllipsis | TextFormatFlags.NoPrefix | TextFormatFlags.VerticalCenter | TextFormatFlags.SingleLine;
        TextRenderer.DrawText(e.Graphics, p.Name, projectFont, new Rectangle(x,e.Bounds.Top+h/10,available,h*2/5), TextColor, flags);
        string path = p.Folder.StartsWith(home + "\\", StringComparison.OrdinalIgnoreCase) ? "~" + p.Folder.Substring(home.Length) : p.Folder;
        TextRenderer.DrawText(e.Graphics, path, pathFont, new Rectangle(x,e.Bounds.Top+h/2,available,h*2/5), Muted, flags);
    }

    private void OpenSelected() {
        var p = list.SelectedItem as RecentProject;
        if (p == null) return;
        if (!Directory.Exists(p.Folder)) {
            MessageBox.Show(this, p.Folder, "폴더를 찾을 수 없습니다", MessageBoxButtons.OK, MessageBoxIcon.Information);
            return;
        }
        SelectedFolder = p.Folder;
        DialogResult = DialogResult.OK;
    }

    private void Browse() {
        using (var picker = new FolderBrowserDialog()) {
            picker.Description = "LightEdit에서 열 폴더 선택";
            picker.SelectedPath = Directory.Exists(Path.Combine(home, "IdeaProjects")) ? Path.Combine(home, "IdeaProjects") : home;
            if (picker.ShowDialog(this) != DialogResult.OK) return;
            SelectedFolder = picker.SelectedPath;
            DialogResult = DialogResult.OK;
        }
    }

    protected override void Dispose(bool disposing) {
        if (disposing) { projectFont.Dispose(); pathFont.Dispose(); }
        base.Dispose(disposing);
    }
}
