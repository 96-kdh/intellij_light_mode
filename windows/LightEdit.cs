using System;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Xml;
using System.Xml.Linq;
using System.Runtime.InteropServices;
using System.Windows.Forms;

[assembly: AssemblyTitle("LightEdit")]
[assembly: AssemblyProduct("LightEdit")]

internal static class LightEdit {
    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern int SetCurrentProcessExplicitAppUserModelID(string appId);
    [DllImport("user32.dll")]
    private static extern bool SetProcessDpiAwarenessContext(IntPtr context);
    [DllImport("shell32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern void SHChangeNotify(int change, uint flags, string path, IntPtr unused);

    [STAThread]
    private static int Main(string[] folders) {
        if (folders.Length > 1 && folders[0] == "--refresh-shell-icons") {
            const int updateItem = 0x2000;
            const uint pathW = 0x0005, flushNoWait = 0x2000;
            foreach (string path in folders.Skip(1)) SHChangeNotify(updateItem, pathW | flushNoWait, path, IntPtr.Zero);
            return 0;
        }
        if ((folders.Length == 2 || folders.Length == 3) && folders[0] == "--make-icon") {
            try {
                byte[] icon = folders.Length == 3 ? File.ReadAllBytes(folders[2]) : CornerIcon.Create(folders[1]);
                Console.WriteLine(Convert.ToBase64String(icon));
                return 0;
            }
            catch (Exception e) { Console.Error.WriteLine(e.Message); return 1; }
        }
        if (folders.Length == 1 && folders[0] == "--list-recent") {
            try { RecentProjects.WriteMenu(Console.OpenStandardOutput()); return 0; }
            catch (Exception e) { Console.Error.WriteLine(e.Message); return 1; }
        }
        try {
            string home = InstallationSettings.Home;
            bool forceQuickStart = folders.Length == 1 && folders[0] == "--quick-start";
            if (forceQuickStart || (folders.Length == 0 && File.Exists(Path.Combine(InstallationSettings.Data, @"User\quick-start")))) {
                SetCurrentProcessExplicitAppUserModelID(InstallationSettings.Read("appId"));
                try { SetProcessDpiAwarenessContext(new IntPtr(-4)); } catch (EntryPointNotFoundException) { }
                Application.EnableVisualStyles();
                using (var welcome = new ProjectChooser(RecentProjects.Read(), home)) {
                    if (welcome.ShowDialog() != DialogResult.OK) return 0;
                    folders = new[] { welcome.SelectedFolder };
                }
            }
            string[] roots = folders.Select(Path.GetFullPath).ToArray();
            foreach (string root in roots) {
                if (!Directory.Exists(root)) throw new DirectoryNotFoundException(root);
            }
            string script = Path.Combine(InstallationSettings.App, "ij-light.ps1");
            if (!File.Exists(script)) throw new FileNotFoundException("Missing PowerShell launcher", script);
            var info = new ProcessStartInfo {
                FileName = Path.Combine(Environment.SystemDirectory, @"WindowsPowerShell\v1.0\powershell.exe"),
                Arguments = "-NoLogo -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File " + QuotePath(script) + " " +
                    (roots.Length == 0 ? "-ShowWelcome" : String.Join(" ", roots.Select(QuotePath))),
                UseShellExecute = false,
                CreateNoWindow = true
            };
            // A folder opened from IDEA must use this installation even if IDEA normalized LOCALAPPDATA.
            info.EnvironmentVariables["LOCALAPPDATA"] = Directory.GetParent(InstallationSettings.Data).FullName;
            using (Process child = Process.Start(info)) {
                child.WaitForExit();
                if (child.ExitCode != 0) throw new InvalidOperationException("ij-light.ps1 exit " + child.ExitCode);
            }
            return 0;
        } catch (Exception e) {
            MessageBox.Show(e.Message, "LightEdit", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }
    }

    // Windows paths cannot contain quotes. Double final backslashes before the closing quote.
    private static string QuotePath(string path) {
        int trailing = path.Length - path.TrimEnd('\\').Length;
        return "\"" + path + new String('\\', trailing) + "\"";
    }
}

internal static class InstallationSettings {
    internal static readonly string App = AppDomain.CurrentDomain.BaseDirectory;
    // IDEA may normalize LOCALAPPDATA. The install marker travels with this particular launcher.
    internal static string Data { get { return File.ReadAllText(Path.Combine(App, ".lightedit-install")); } }
    internal static readonly string Home = Environment.GetEnvironmentVariable("USERPROFILE")
        ?? Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);

    internal static string Read(string name, string fallback = null) {
        string path = Path.Combine(Data, @"App\installation.xml");
        var settings = new XmlReaderSettings { DtdProcessing = DtdProcessing.Prohibit, XmlResolver = null };
        using (var reader = XmlReader.Create(path, settings)) {
            var root = XDocument.Load(reader).Root;
            var element = root.Element(name);
            if (element == null && fallback != null) element = root.Element(fallback);
            if (element == null || String.IsNullOrEmpty(element.Value)) throw new InvalidDataException("Missing LightEdit setting: " + name);
            return element.Value;
        }
    }
}
