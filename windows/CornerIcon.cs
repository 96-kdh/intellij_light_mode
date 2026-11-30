using System;
using System.ComponentModel;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;

// Compose the corner badge locally using the icon that came with the selected IDEA.
internal static class CornerIcon {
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
