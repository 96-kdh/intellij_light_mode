using System;
using System.ComponentModel;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;

// Compose the corner badge locally using the icon that came with the selected IDEA.
internal static class CornerIcon {
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr BeginUpdateResource(string file, bool deleteExistingResources);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool UpdateResource(IntPtr handle, IntPtr type, IntPtr name, ushort language,
        byte[] data, int length);
    [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool EndUpdateResource(IntPtr handle, bool discard);
    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr LoadImage(IntPtr instance, string file, uint type, int width, int height, uint flags);
    [DllImport("user32.dll")]
    private static extern bool DestroyIcon(IntPtr icon);

    private static Bitmap ReadIdeaIcon(string launcher) {
        string file = Path.Combine(Path.GetDirectoryName(launcher), "idea.ico");
        if (!File.Exists(file)) {
            using (var fallback = Icon.ExtractAssociatedIcon(launcher)) {
                if (fallback == null) throw new InvalidDataException("Could not read the installed IDEA icon.");
                return fallback.ToBitmap();
            }
        }
        // System.Drawing.Icon can pick 64px when an ICO also contains a 256px entry (encoded as size zero).
        IntPtr handle = LoadImage(IntPtr.Zero, file, 1 /* IMAGE_ICON */, 256, 256, 0x10 /* LR_LOADFROMFILE */);
        if (handle == IntPtr.Zero) throw new Win32Exception();
        try {
            using (var icon = Icon.FromHandle(handle)) return icon.ToBitmap();
        } finally { DestroyIcon(handle); }
    }

    // Work on a new copy of this launcher. The packaged executable and IDEA remain usable during setup.
    internal static void CopyLauncher(string destination, byte[] ico) {
        if (ico.Length < 6 || BitConverter.ToUInt16(ico, 0) != 0 || BitConverter.ToUInt16(ico, 2) != 1)
            throw new InvalidDataException("Invalid ICO header.");
        int count = BitConverter.ToUInt16(ico, 4);
        if (count == 0 || count == ushort.MaxValue || 6 + 16 * count > ico.Length)
            throw new InvalidDataException("Invalid ICO directory.");
        File.Copy(Assembly.GetExecutingAssembly().Location, destination);
        IntPtr handle = BeginUpdateResource(destination, false);
        if (handle == IntPtr.Zero) throw new Win32Exception();
        try {
            using (var directory = new MemoryStream())
            using (var writer = new BinaryWriter(directory)) {
                writer.Write(ico, 0, 6);
                for (int i = 0; i < count; i++) {
                    int entry = 6 + 16 * i;
                    uint length = BitConverter.ToUInt32(ico, entry + 8);
                    uint offset = BitConverter.ToUInt32(ico, entry + 12);
                    if (length == 0 || offset < 6 + 16 * count || (long)offset + length > ico.Length)
                        throw new InvalidDataException("Invalid ICO image.");
                    var frame = new byte[length];
                    Buffer.BlockCopy(ico, (int)offset, frame, 0, frame.Length);
                    int id = i + 2; // The native C# compiler assigns the template's icon images starting at 2.
                    if (!UpdateResource(handle, (IntPtr)3, (IntPtr)id, 0, frame, frame.Length))
                        throw new Win32Exception();
                    writer.Write(ico, entry, 12);
                    writer.Write((ushort)id); // A group icon references resource IDs instead of file offsets.
                }
                byte[] group = directory.ToArray();
                if (!UpdateResource(handle, (IntPtr)14, (IntPtr)32512, 0, group, group.Length))
                    throw new Win32Exception();
            }
        } catch {
            EndUpdateResource(handle, true);
            throw;
        }
        if (!EndUpdateResource(handle, false)) throw new Win32Exception();
    }

    private static GraphicsPath RoundedSquare(float start, float side, float radius) {
        var path = new GraphicsPath();
        float diameter = 2 * radius;
        float far = start + side - diameter;
        path.AddArc(start, start, diameter, diameter, 180, 90);
        path.AddArc(far, start, diameter, diameter, 270, 90);
        path.AddArc(far, far, diameter, diameter, 0, 90);
        path.AddArc(start, far, diameter, diameter, 90, 90);
        path.CloseFigure();
        return path;
    }

    private static byte[] Frame(Bitmap source, int size) {
        using (var canvas = new Bitmap(size, size, PixelFormat.Format32bppArgb))
        using (var graphics = Graphics.FromImage(canvas))
        using (var wrap = new ImageAttributes())
        using (var outline = new SolidBrush(Color.FromArgb(16, 29, 34)))
        using (var mint = new SolidBrush(Color.FromArgb(108, 229, 195)))
        using (var letter = new SolidBrush(Color.FromArgb(14, 53, 49)))
        using (var outer = RoundedSquare(136, 120, 26))
        using (var inner = RoundedSquare(143, 106, 21))
        using (var png = new MemoryStream()) {
            graphics.InterpolationMode = InterpolationMode.HighQualityBicubic;
            graphics.PixelOffsetMode = PixelOffsetMode.Half;
            wrap.SetWrapMode(WrapMode.TileFlipXY);
            if (size == source.Width && size == source.Height) graphics.DrawImageUnscaled(source, 0, 0);
            else graphics.DrawImage(source, new Rectangle(0, 0, size, size), 0, 0, source.Width, source.Height,
                GraphicsUnit.Pixel, wrap);
            graphics.ScaleTransform(size / 256f, size / 256f);
            graphics.SmoothingMode = SmoothingMode.AntiAlias;
            graphics.FillPath(outline, outer);
            graphics.FillPath(mint, inner);
            graphics.FillPolygon(letter, new[] {
                new Point(172, 163), new Point(191, 163), new Point(191, 211),
                new Point(223, 211), new Point(223, 228), new Point(172, 228)
            });
            canvas.Save(png, ImageFormat.Png);
            return png.ToArray();
        }
    }

    internal static byte[] Create(string ideaLauncher) {
        using (var source = ReadIdeaIcon(ideaLauncher))
        using (var stream = new MemoryStream())
        using (var writer = new BinaryWriter(stream)) {
            int[] sizes = { 16, 20, 24, 32, 40, 48, 64, 128, 256 };
            var frames = new byte[sizes.Length][];
            writer.Write((ushort)0);
            writer.Write((ushort)1);
            writer.Write((ushort)sizes.Length);
            int offset = 6 + 16 * sizes.Length;
            for (int i = 0; i < sizes.Length; i++) {
                int size = sizes[i];
                frames[i] = Frame(source, size);
                byte dimension = (byte)(size == 256 ? 0 : size);
                writer.Write(dimension);
                writer.Write(dimension);
                writer.Write((ushort)0); // Palette size and reserved byte.
                writer.Write((ushort)1);
                writer.Write((ushort)32);
                writer.Write(frames[i].Length);
                writer.Write(offset);
                offset += frames[i].Length;
            }
            foreach (byte[] frame in frames) writer.Write(frame);
            return stream.ToArray();
        }
    }
}
