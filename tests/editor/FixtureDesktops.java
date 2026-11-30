package lighteditfixture;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.COM.Unknown;
import com.sun.jna.platform.win32.Guid.GUID;
import com.sun.jna.platform.win32.Ole32;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;

import java.awt.Window;
import java.util.List;

/** IVirtualDesktopManager for our fixture HWNDs. Never creates, removes, or switches a desktop. */
final class FixtureDesktops extends Unknown implements AutoCloseable {
  private final boolean uninitialize;

  FixtureDesktops() {
    int init = Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED).intValue();
    uninitialize = init >= 0;
    if (init != 0x80010106) check(init);
    var pointer = new PointerByReference();
    int hr = Ole32.INSTANCE.CoCreateInstance(new GUID("{aa509086-5ca9-4c25-8f95-589d3c07b48a}"), null, 1 | 4,
      new GUID("{a5cd92ff-29be-454c-8d04-d82879fb3f1b}"), pointer).intValue();
    if (hr < 0 && uninitialize) Ole32.INSTANCE.CoUninitialize();
    check(hr);
    setPointer(pointer.getValue());
  }

  void moveToOtherDesktop(Window w, List<String> desktopIds) {
    Pointer hwnd = Native.getComponentPointer(w);
    var current = new GUID();
    check(_invokeNativeInt(4, new Object[]{getPointer(), hwnd, current.getPointer()}));
    current.read();
    String other = desktopIds.stream().filter(id -> !current.toGuidString().equalsIgnoreCase(id)).findFirst().orElseThrow();
    var target = new GUID(other);
    check(_invokeNativeInt(5, new Object[]{getPointer(), hwnd, target.getPointer()}));
  }

  boolean isCurrent(Window w) {
    var value = new IntByReference();
    check(_invokeNativeInt(3, new Object[]{getPointer(), Native.getComponentPointer(w), value}));
    return value.getValue() != 0;
  }

  @Override public void close() {
    try { Release(); } finally { if (uninitialize) Ole32.INSTANCE.CoUninitialize(); }
  }

  private static void check(int hr) { if (hr < 0) throw new AssertionError("Virtual desktop HRESULT 0x" + Integer.toHexString(hr)); }
}
