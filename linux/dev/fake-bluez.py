#!/usr/bin/env python3
"""A pretend Bluetooth service, to test pairing (shifttv-shell/src/pairing.rs) with the real bluetoothctl.

Needs root, python3-dbus, python3-gi, and a system bus with no BlueZ on it:
    mkdir -p /run/dbus && dbus-daemon --system --fork
    python3 linux/dev/fake-bluez.py

It "finds" one device for each way of pairing:
    Pretend Keyboard   shows a code to type on it (accepts it after 4 seconds)
    Pretend Phone      asks whether both show 001234
    Pretend Old Remote wants its own code typed: 0000
    Pretend Remote     needs nothing
    Pretend Sleeper    never answers
What it was told is printed.
"""
import dbus, dbus.service, dbus.mainloop.glib
from gi.repository import GLib

dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
bus = dbus.SystemBus()
name = dbus.service.BusName("org.bluez", bus)
PROPS, OM = "org.freedesktop.DBus.Properties", "org.freedesktop.DBus.ObjectManager"
agent = None


class Error(dbus.DBusException):
    def __init__(self, kind, text):
        super().__init__(text)
        self._dbus_error_name = "org.bluez.Error." + kind


class Object(dbus.service.Object):
    def __init__(self, path, iface, props):
        self.path, self.iface, self.props = path, iface, props
        super().__init__(bus, path)

    @dbus.service.method(PROPS, in_signature="ss", out_signature="v")
    def Get(self, i, k):
        return self.props[k]

    @dbus.service.method(PROPS, in_signature="s", out_signature="a{sv}")
    def GetAll(self, i):
        return self.props if i == self.iface else {}

    @dbus.service.method(PROPS, in_signature="ssv")
    def Set(self, i, k, v):
        print("set", self.path, k, v, flush=True)
        self.change(k, v)

    def change(self, k, v):
        self.props[k] = v
        self.PropertiesChanged(self.iface, {k: v}, [])

    @dbus.service.signal(PROPS, signature="sa{sv}as")
    def PropertiesChanged(self, i, c, x):
        pass


class Adapter(Object):
    @dbus.service.method("org.bluez.Adapter1")
    def StartDiscovery(self):
        pass

    @dbus.service.method("org.bluez.Adapter1")
    def StopDiscovery(self):
        pass

    @dbus.service.method("org.bluez.Adapter1", in_signature="a{sv}")
    def SetDiscoveryFilter(self, f):
        pass

    @dbus.service.method("org.bluez.Adapter1", in_signature="o")
    def RemoveDevice(self, d):
        for x in devices:
            if x.path == d:
                x.change("Paired", False)


class Agents(dbus.service.Object):
    @dbus.service.method("org.bluez.AgentManager1", in_signature="os", sender_keyword="who")
    def RegisterAgent(self, path, cap, who=None):
        global agent
        agent = dbus.Interface(bus.get_object(who, path, introspect=False), "org.bluez.Agent1")

    @dbus.service.method("org.bluez.AgentManager1", in_signature="o")
    def UnregisterAgent(self, path):
        pass

    @dbus.service.method("org.bluez.AgentManager1", in_signature="o")
    def RequestDefaultAgent(self, path):
        pass


class Device(Object):
    def __init__(self, n, title, icon, how):
        mac = f"AA:BB:CC:00:00:{n:02X}"
        self.how = how
        super().__init__("/org/bluez/hci0/dev_" + mac.replace(":", "_"), "org.bluez.Device1", {
            "Address": mac, "AddressType": "public", "Name": title, "Alias": title, "Icon": icon,
            "Paired": False, "Bonded": False, "Trusted": False, "Blocked": False, "Connected": False,
            "LegacyPairing": False, "Adapter": dbus.ObjectPath("/org/bluez/hci0"), "UUIDs": dbus.Array([], signature="s")})

    @dbus.service.method("org.bluez.Device1", async_callbacks=("ok", "fail"))
    def Pair(self, ok, fail):
        self.fail = fail

        def done(answer=None):
            print(self.props["Alias"], "was told", answer if answer is None else str(answer), flush=True)
            if self.how == "pin" and str(answer) != "0000":
                return fail(Error("AuthenticationFailed", "Authentication Failed"))
            self.change("Paired", True)
            ok()

        def no(e):
            print(self.props["Alias"], "refused:", e.get_dbus_name(), flush=True)
            fail(Error("AuthenticationFailed", "Authentication Failed"))

        p = dbus.ObjectPath(self.path)
        if self.how == "show":
            agent.DisplayPasskey(p, dbus.UInt32(41234), dbus.UInt16(0), signature="ouq", reply_handler=lambda: None, error_handler=no)
            GLib.timeout_add(4000, lambda: done("the code") or False)
        elif self.how == "compare":
            agent.RequestConfirmation(p, dbus.UInt32(1234), signature="ou", reply_handler=lambda: done("yes"), error_handler=no, timeout=100)
        elif self.how == "pin":
            agent.RequestPinCode(p, signature="o", reply_handler=done, error_handler=no, timeout=100)
        elif self.how == "just":
            agent.RequestAuthorization(p, signature="o", reply_handler=lambda: done("yes"), error_handler=no, timeout=100)

    @dbus.service.method("org.bluez.Device1")
    def CancelPairing(self):
        print(self.props["Alias"], "cancelled", flush=True)
        self.fail(Error("AuthenticationCanceled", "Authentication Canceled"))

    @dbus.service.method("org.bluez.Device1")
    def Connect(self):
        print(self.props["Alias"], "connected", flush=True)
        self.change("Connected", True)


class Root(dbus.service.Object):
    @dbus.service.method(OM, out_signature="a{oa{sa{sv}}}")
    def GetManagedObjects(self):
        all_ = {dbus.ObjectPath(o.path): {o.iface: o.props} for o in [adapter, *devices]}
        all_[dbus.ObjectPath("/org/bluez")] = {"org.bluez.AgentManager1": dbus.Dictionary({}, signature="sv")}
        return all_


adapter = Adapter("/org/bluez/hci0", "org.bluez.Adapter1", {
    "Address": "AA:BB:CC:FF:FF:FF", "AddressType": "public", "Name": "pc", "Alias": "pc", "Powered": True, "Discoverable": False,
    "Pairable": True, "Discovering": False, "Class": dbus.UInt32(0), "UUIDs": dbus.Array([], signature="s")})
devices = [Device(i + 1, *d) for i, d in enumerate([
    ("Pretend Keyboard", "input-keyboard", "show"), ("Pretend Phone", "phone", "compare"),
    ("Pretend Old Remote", "input-keyboard", "pin"), ("Pretend Remote", "input-keyboard", "just"), ("Pretend Sleeper", "input-gaming", "never")])]
agents = Agents(bus, "/org/bluez")
root = Root(bus, "/")
GLib.MainLoop().run()
