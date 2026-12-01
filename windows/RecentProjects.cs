using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Xml;
using System.Xml.Linq;

internal sealed class RecentProject {
    internal string Folder;
    internal string Name;
    internal long Stamp;
    public string AccessibleText { get { return Name + " — " + Folder; } }
}

// Both the welcome window and the IDEA menu read this catalog. Only the launcher writes the LE timestamps.
internal static class RecentProjects {
    internal static List<RecentProject> Read() {
        return Read(InstallationSettings.Home, InstallationSettings.Read("normalConfig"),
            InstallationSettings.Data, InstallationSettings.Read("profileVersion", "ideVersion"));
    }

    internal static List<RecentProject> Read(string home, string config, string data, string version) {
        var catalog = new List<RecentProject>();
        var known = new Dictionary<string, RecentProject>(StringComparer.OrdinalIgnoreCase);
        Action<string, string, long> add = (raw, label, time) => {
            string path = Resolve(raw, home, config);
            if (path == null || String.Equals(path, Path.Combine(config, "light-edit"), StringComparison.OrdinalIgnoreCase)) return;
            RecentProject existing;
            if (known.TryGetValue(path, out existing)) {
                existing.Stamp = Math.Max(existing.Stamp, time);
                return;
            }
            string name = String.IsNullOrWhiteSpace(label) ? Path.GetFileName(path) : label;
            var item = new RecentProject { Folder = path, Name = String.IsNullOrEmpty(name) ? path : name, Stamp = time };
            catalog.Add(item);
            known.Add(path, item);
        };

        var manager = Component(Path.Combine(config, @"options\recentProjects.xml"), "RecentProjectsManager");
        var info = Option(manager, "additionalInfo");
        if (info != null) {
            foreach (var entry in info.Descendants("entry").Reverse()) {
                var meta = entry.Descendants("RecentProjectMetaInfo").FirstOrDefault();
                if (String.Equals(Value(meta, "hidden"), "true", StringComparison.OrdinalIgnoreCase)) continue;
                long activation, opened;
                Int64.TryParse(Value(meta, "activationTimestamp"), out activation);
                Int64.TryParse(Value(meta, "projectOpenTimestamp"), out opened);
                add((string)entry.Attribute("key"), Value(meta, "displayName"), Math.Max(activation, opened));
            }
        } else {
            AddList(Option(manager, "recentPaths"), add);
        }
        // Pick up older 0.2/0.3 installations before they have any per-folder timestamps.
        foreach (string dir in new[] { config }.Concat(PrivateConfigs(data, version))) {
            var light = Component(Path.Combine(dir, @"options\lightFolder.xml"), "LightFolderSettings");
            AddList(Option(light, "recent"), add);
            add(Value(light, "root"), null, 0);
        }
        string recent = Path.Combine(data, "Recent");
        if (Directory.Exists(recent)) {
            foreach (string marker in Directory.GetFiles(recent, "*.txt")) {
                try {
                    long stamp = (File.GetLastWriteTimeUtc(marker).Ticks - 621355968000000000L) / TimeSpan.TicksPerMillisecond;
                    add(File.ReadAllText(marker), null, stamp);
                } catch (IOException) { } catch (UnauthorizedAccessException) { }
            }
            // Removing a row in LightEdit is local to this installation. Opening the folder again clears its marker.
            foreach (string hidden in Directory.GetFiles(recent, "*.hidden")) {
                try {
                    RecentProject item;
                    if (known.TryGetValue(File.ReadAllText(hidden), out item)) catalog.Remove(item);
                } catch (IOException) { } catch (UnauthorizedAccessException) { }
            }
        }
        return catalog.OrderByDescending(project => project.Stamp).ToList();
    }

    private static IEnumerable<string> PrivateConfigs(string data, string version) {
        string profiles = Path.Combine(data, version);
        return Directory.Exists(profiles)
            ? Directory.GetDirectories(profiles).Select(p => Path.Combine(p, "config"))
            : Enumerable.Empty<string>();
    }

    private static XElement Component(string file, string name) {
        if (!File.Exists(file)) return null;
        try {
            using (var stream = new FileStream(file, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete))
            using (var reader = XmlReader.Create(stream, new XmlReaderSettings { DtdProcessing = DtdProcessing.Prohibit, XmlResolver = null })) {
                return XDocument.Load(reader).Root.Elements("component").FirstOrDefault(c => (string)c.Attribute("name") == name);
            }
        } catch (IOException) { return null; }
        catch (UnauthorizedAccessException) { return null; }
        catch (XmlException) { return null; }
    }

    private static XElement Option(XElement parent, string name) {
        return parent == null ? null : parent.Elements("option").FirstOrDefault(x => (string)x.Attribute("name") == name);
    }
    private static string Value(XElement parent, string name) {
        if (parent == null) return null;
        var option = Option(parent, name);
        return (string)parent.Attribute(name) ?? (option == null ? null : (string)option.Attribute("value"));
    }
    private static void AddList(XElement list, Action<string, string, long> add) {
        if (list != null) foreach (var item in list.Descendants("option")) add((string)item.Attribute("value"), null, 0);
    }

    private static string Resolve(string raw, string home, string config) {
        if (String.IsNullOrWhiteSpace(raw)) return null;
        string path = raw.Replace("$USER_HOME$", home).Replace("$APPLICATION_CONFIG_DIR$", config).Replace('/', '\\');
        if (path.StartsWith(@"~\")) path = Path.Combine(home, path.Substring(2));
        try {
            if (!(path.StartsWith(@"\\") || (path.Length >= 3 && path[1] == ':' && path[2] == '\\'))) return null;
            path = Path.GetFullPath(path);
            if (path.Length > Path.GetPathRoot(path).Length) path = path.TrimEnd('\\');
            if (String.Equals(Path.GetExtension(path), ".ipr", StringComparison.OrdinalIgnoreCase) && !Directory.Exists(path))
                path = Path.GetDirectoryName(path);
            return path;
        } catch (ArgumentException) { return null; }
        catch (NotSupportedException) { return null; }
        catch (PathTooLongException) { return null; }
    }

    internal static void WriteMenu(Stream output) {
        using (var writer = XmlWriter.Create(output, new XmlWriterSettings { Encoding = new System.Text.UTF8Encoding(false) })) {
            writer.WriteStartElement("projects");
            foreach (var project in Read()) {
                writer.WriteStartElement("project");
                writer.WriteAttributeString("name", project.Name);
                writer.WriteAttributeString("path", project.Folder);
                writer.WriteEndElement();
            }
            writer.WriteEndElement();
        }
    }
}
