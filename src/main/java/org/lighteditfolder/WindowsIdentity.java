package org.lighteditfolder;

import com.intellij.openapi.diagnostic.Logger;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;
import com.sun.jna.platform.win32.COM.Unknown;
import com.sun.jna.platform.win32.Guid.GUID;
import com.sun.jna.platform.win32.Ole32;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;

import javax.swing.ImageIcon;
import javax.swing.JFrame;
import java.awt.Image;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Windows uses the same explicit AppUserModelID on the LightEdit HWND and its Start menu shortcut. */
public final class WindowsIdentity {
  private static final GUID PROPERTY_STORE = new GUID("{886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99}");
  private static final int VT_LPWSTR = 31;
  private static final int RELAUNCH_COMMAND = 2;
  private static final int RELAUNCH_ICON = 3;
  private static final int RELAUNCH_NAME = 4;
  private static final int APP_USER_MODEL_ID = 5;
  private static final int DWMWA_CLOAK = 13;

  private WindowsIdentity() {}

  static void applyTo(JFrame frame) {
    if (frame == null || !frame.isDisplayable()) return;
    Logger log = Logger.getInstance(WindowsIdentity.class);
    try {
      var icons = new ArrayList<Image>();
      Path localIcons = WindowsInstallation.app().resolve("window-icons");
      for (int size : List.of(256, 128, 64, 48, 40, 32, 24, 20, 16)) {
        String name = size == 256 ? "lightedit.png" : "lightedit-" + size + ".png";
        Path custom = localIcons.resolve(name);
        URL resource = Files.isRegularFile(custom) ? custom.toUri().toURL() : WindowsIdentity.class.getResource("/icons/" + name);
        if (resource == null) throw new IOException("Missing icon: " + name);
        icons.add(new ImageIcon(resource).getImage());
      }
      frame.setIconImages(icons);
      updateStore(Native.getComponentPointer(frame), null, false);
      log.info("LightEdit window AppUserModelID verified: " + WindowsInstallation.appId());
    }
    catch (IOException | RuntimeException | LinkageError e) {
      log.warn("Cannot apply Windows LightEdit identity", e);
    }
  }

  static void clearFrom(JFrame frame) {
    if (frame == null || !frame.isDisplayable()) return;
    try { updateStore(Native.getComponentPointer(frame), null, true); }
    catch (RuntimeException | LinkageError e) {
      Logger.getInstance(WindowsIdentity.class).warn("Cannot clear LightEdit window properties", e);
    }
  }

  static void setCloaked(JFrame frame, boolean cloaked) {
    if (!frame.isDisplayable()) {
      if (!cloaked) return;
      frame.addNotify();
    }
    try (Memory value = new Memory(Integer.BYTES)) {
      value.setInt(0, cloaked ? 1 : 0);
      check(DesktopWindowManager.INSTANCE.DwmSetWindowAttribute(
        Native.getComponentPointer(frame), DWMWA_CLOAK, value, Integer.BYTES));
    }
    catch (RuntimeException | LinkageError e) {
      Logger.getInstance(WindowsIdentity.class).debug("Unable to set the platform frame's DWM visibility", e);
    }
  }

  private interface DesktopWindowManager extends StdCallLibrary {
    DesktopWindowManager INSTANCE = Native.load("dwmapi", DesktopWindowManager.class);
    int DwmSetWindowAttribute(Pointer hwnd, int attribute, Pointer value, int size);
  }

  public static void setShortcutId(Path shortcut) {
    updateStore(null, shortcut.toAbsolutePath(), false);
  }

  public interface Shell extends StdCallLibrary {
    Shell INSTANCE = Native.load("shell32", Shell.class);
    int SHGetPropertyStoreForWindow(Pointer hwnd, GUID iid, PointerByReference store);
    int SHGetPropertyStoreFromParsingName(WString path, Pointer bindContext, int flags, GUID iid, PointerByReference store);
  }

  public interface Ole extends StdCallLibrary {
    Ole INSTANCE = Native.load("ole32", Ole.class);
    int PropVariantClear(Pointer value);
  }

  @Structure.FieldOrder({"fmtid", "pid"})
  public static final class AppPropertyKey extends Structure {
    public GUID fmtid = new GUID("{9F4C2855-9F79-4B39-A8D0-E1D42DE1D5F3}");
    public int pid;

    AppPropertyKey(int propertyId) { pid = propertyId; write(); }
  }

  private static void updateStore(Pointer hwnd, Path shortcut, boolean clear) {
    int init = Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED).intValue();
    if (init != 0x80010106) check(init); // RPC_E_CHANGED_MODE: the thread already has a COM apartment.
    try {
      PointerByReference result = new PointerByReference();
      if (shortcut == null) check(Shell.INSTANCE.SHGetPropertyStoreForWindow(hwnd, PROPERTY_STORE, result));
      else check(Shell.INSTANCE.SHGetPropertyStoreFromParsingName(new WString(shortcut.toString()), null,
        2 /* GPS_READWRITE */, PROPERTY_STORE, result));
      Store store = new Store(result.getValue());
      try { store.update(shortcut != null, clear); }
      finally { store.Release(); }
    }
    finally { if (init >= 0) Ole32.INSTANCE.CoUninitialize(); }
  }

  private static final class Store extends Unknown {
    Store(Pointer pointer) { super(pointer); }

    void update(boolean saveShortcut, boolean clear) {
      if (!saveShortcut) {
        Path launcher = clear ? null : FolderLauncher.executable();
        if (clear || launcher != null) {
          // Setting the AppID tells Explorer to read these properties, so publish it last.
          setString(RELAUNCH_COMMAND, clear ? null : "\"" + launcher + "\"");
          setString(RELAUNCH_NAME, clear ? null : "LightEdit");
          setString(RELAUNCH_ICON, clear ? null : WindowsInstallation.shellIcon(launcher) + ",0");
        }
      }
      setString(APP_USER_MODEL_ID, clear ? null : WindowsInstallation.appId());
      if (saveShortcut) check(_invokeNativeInt(7, new Object[]{getPointer()})); // IPropertyStore::Commit
      if (!clear) verifyAppId();
    }

    private void setString(int propertyId, String content) {
      AppPropertyKey key = new AppPropertyKey(propertyId);
      // A PROPVARIANT is 24 bytes on Win64, 16 on Win32. Its value union starts at offset 8.
      try (Memory value = new Memory(Native.POINTER_SIZE == 8 ? 24 : 16);
           Memory text = content == null ? null : new Memory((content.length() + 1L) * Native.WCHAR_SIZE)) {
        value.clear();
        if (text != null) {
          text.setWideString(0, content);
          value.setShort(0, (short)VT_LPWSTR);
          value.setPointer(8, text);
        }
        check(_invokeNativeInt(6, new Object[]{getPointer(), key.getPointer(), value})); // SetValue; VT_EMPTY clears the property.
      }
    }

    private void verifyAppId() {
      AppPropertyKey key = new AppPropertyKey(APP_USER_MODEL_ID);
      try (Memory value = new Memory(Native.POINTER_SIZE == 8 ? 24 : 16)) {
        value.clear();
        check(_invokeNativeInt(5, new Object[]{getPointer(), key.getPointer(), value})); // GetValue
        try {
          if (value.getShort(0) != VT_LPWSTR || !WindowsInstallation.appId().equals(value.getPointer(8).getWideString(0))) {
            throw new IllegalStateException("Windows did not retain the LightEdit AppUserModelID");
          }
        }
        finally { Ole.INSTANCE.PropVariantClear(value); }
      }
    }
  }

  private static void check(int hr) {
    if (hr < 0) throw new IllegalStateException("Windows property store HRESULT 0x" + Integer.toHexString(hr));
  }
}
