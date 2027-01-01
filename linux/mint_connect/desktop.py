"""Adaptateurs desktop Cinnamon, isolés du cœur réseau."""
from __future__ import annotations

import shutil
import subprocess
from pathlib import Path
from typing import Any, Callable, Dict, List, Optional


class DesktopError(RuntimeError):
    pass


class DesktopAdapter:
    """Interface des fonctions système ; les méthodes peuvent être simulées dans les tests."""

    def get_clipboard(self) -> str:
        return ""

    def set_clipboard(self, text: str) -> None:
        raise DesktopError("presse-papiers GTK non initialisé")

    def show_notification(self, title: str, text: str) -> None:
        raise DesktopError("notifications non initialisées")

    def media_action(self, action: str, player: str = "") -> None:
        raise DesktopError("MPRIS non disponible")

    def media_state(self) -> List[Dict[str, Any]]:
        return []

    def remote_action(self, body: Dict[str, Any]) -> None:
        raise DesktopError("entrée distante non disponible")

    def set_volume(self, volume: int, muted: Optional[bool] = None) -> None:
        raise DesktopError("volume non disponible")

    def run_command(self, command_id: str) -> Dict[str, Any]:
        raise DesktopError("commandes non configurées")


class GtkDesktopAdapter(DesktopAdapter):
    def __init__(self):
        import gi
        gi.require_version("Gtk", "3.0")
        from gi.repository import Gtk, Gdk
        self._Gtk = Gtk
        self._Gdk = Gdk
        self._clipboard_owner = False

    def get_clipboard(self) -> str:
        clipboard = self._Gtk.Clipboard.get(self._Gdk.SELECTION_CLIPBOARD)
        return clipboard.wait_for_text() or ""

    def set_clipboard(self, text: str) -> None:
        clipboard = self._Gtk.Clipboard.get(self._Gdk.SELECTION_CLIPBOARD)
        clipboard.set_text(text, -1)
        clipboard.store()
        self._clipboard_owner = True

    def show_notification(self, title: str, text: str) -> None:
        try:
            import gi
            gi.require_version("Notify", "0.7")
            from gi.repository import Notify
            Notify.init("Mint Connect")
            notification = Notify.Notification.new(title, text, "dialog-information")
            notification.show()
            return
        except Exception:
            pass
        if shutil.which("notify-send"):
            subprocess.run(["notify-send", "--", title, text], check=False, timeout=10)
        else:
            raise DesktopError("notify-send ou libnotify indisponible")

    def _run_optional(self, command: List[str]) -> None:
        if not shutil.which(command[0]):
            raise DesktopError(f"{command[0]} n'est pas installé")
        try:
            subprocess.run(command, check=True, timeout=15, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        except (OSError, subprocess.SubprocessError) as exc:
            raise DesktopError(str(exc)) from exc

    _MPRIS_PREFIX = "org.mpris.MediaPlayer2."
    _MPRIS_PATH = "/org/mpris/MediaPlayer2"
    _MPRIS_INTERFACE = "org.mpris.MediaPlayer2.Player"

    def _dbus_player_names(self) -> List[str]:
        from gi.repository import Gio, GLib
        try:
            result = Gio.DBus.session.call_sync(
                "org.freedesktop.DBus", "/org/freedesktop/DBus", "org.freedesktop.DBus",
                "ListNames", None, GLib.VariantType("(as)"), Gio.DBusCallFlags.NONE, 2000, None,
            )
            return [str(name) for name in result.unpack()[0] if str(name).startswith(self._MPRIS_PREFIX)]
        except Exception as exc:
            raise DesktopError(f"D-Bus de session indisponible: {exc}") from exc

    def _dbus_properties(self, bus_name: str) -> Dict[str, Any]:
        from gi.repository import Gio, GLib
        try:
            result = Gio.DBus.session.call_sync(
                bus_name, self._MPRIS_PATH, "org.freedesktop.DBus.Properties", "GetAll",
                GLib.Variant("(s)", (self._MPRIS_INTERFACE,)), GLib.VariantType("(a{sv})"),
                Gio.DBusCallFlags.NONE, 2000, None,
            )
            return result.unpack()[0]
        except Exception as exc:
            raise DesktopError(f"propriétés MPRIS illisibles: {exc}") from exc

    @staticmethod
    def _plain_variant(value: Any) -> Any:
        from gi.repository import GLib
        if isinstance(value, GLib.Variant):
            return GtkDesktopAdapter._plain_variant(value.unpack())
        if isinstance(value, dict):
            return {key: GtkDesktopAdapter._plain_variant(item) for key, item in value.items()}
        if isinstance(value, (list, tuple)):
            return [GtkDesktopAdapter._plain_variant(item) for item in value]
        return value

    def media_state(self) -> List[Dict[str, Any]]:
        states = []
        for bus_name in self._dbus_player_names():
            try:
                properties = self._plain_variant(self._dbus_properties(bus_name))
                metadata = properties.get("Metadata", {}) or {}
                player = bus_name[len(self._MPRIS_PREFIX):]
                states.append({
                    "player": player,
                    "isPlaying": properties.get("PlaybackStatus") == "Playing",
                    "title": str(metadata.get("xesam:title", "")),
                    "artist": str(metadata.get("xesam:artist", "")),
                    "album": str(metadata.get("xesam:album", "")),
                    "length": int(metadata.get("mpris:length", 0) or 0) // 1000000,
                    "volume": int(float(properties.get("Volume", 1.0)) * 100),
                })
            except (DesktopError, TypeError, ValueError):
                continue
        return states

    def media_action(self, action: str, player: str = "") -> None:
        commands = {
            "Play": "play", "Pause": "pause", "PlayPause": "play-pause",
            "Next": "next", "Previous": "previous", "Stop": "stop",
        }
        if action not in commands:
            raise DesktopError(f"action multimédia inconnue: {action}")
        if shutil.which("playerctl"):
            command = ["playerctl"]
            if player:
                command += ["-p", player]
            self._run_optional(command + [commands[action]])
            return
        # Fallback natif D-Bus : aucun playerctl ni dépendance KDE requis.
        from gi.repository import Gio
        names = self._dbus_player_names()
        bus_name = ""
        for candidate in names:
            if not player or candidate == self._MPRIS_PREFIX + player or candidate.endswith("." + player):
                bus_name = candidate
                break
        if not bus_name:
            raise DesktopError("aucun lecteur MPRIS disponible")
        try:
            Gio.DBus.session.call_sync(
                bus_name, self._MPRIS_PATH, self._MPRIS_INTERFACE, action,
                None, None, Gio.DBusCallFlags.NONE, 2000, None,
            )
        except Exception as exc:
            raise DesktopError(f"commande MPRIS refusée: {exc}") from exc

    def remote_action(self, body: Dict[str, Any]) -> None:
        if not shutil.which("xdotool"):
            raise DesktopError("xdotool est requis pour l'entrée distante")
        if body.get("singleclick") or body.get("doubleclick") or body.get("rightclick") or body.get("middleclick"):
            button = 3 if body.get("rightclick") else 2 if body.get("middleclick") else 1
            count = 2 if body.get("doubleclick") else 1
            self._run_optional(["xdotool"] + ["click", str(button)] * count)
            return
        if "dx" in body or "dy" in body:
            if body.get("scroll"):
                # Un scroll vertical est représenté par une molette xdotool.
                direction = 5 if float(body.get("dy", 0)) > 0 else 4
                self._run_optional(["xdotool", "click", str(direction)])
            else:
                self._run_optional(["xdotool", "mousemove_relative", "--", str(int(body.get("dx", 0))),
                                    str(int(body.get("dy", 0)))])
            return
        modifiers: List[str] = []
        for key, flag in (("ctrl", "ctrl"), ("alt", "alt"), ("shift", "shift"), ("super", "super")):
            if body.get(key):
                modifiers.append(flag)
        key = body.get("key")
        special = body.get("specialKey")
        if key:
            self._run_optional(["xdotool", "key"] + modifiers + [str(key)])
        elif isinstance(special, int):
            names = {1: "BackSpace", 2: "Tab", 3: "Return", 4: "Left", 5: "Up", 6: "Right", 7: "Down",
                     8: "Page_Up", 9: "Page_Down", 10: "Home", 11: "End", 12: "Insert", 13: "Delete",
                     14: "Escape", 15: "F1", 16: "F2", 17: "F3", 18: "F4", 19: "F5", 20: "F6",
                     21: "F7", 22: "F8", 23: "F9", 24: "F10", 25: "F11", 26: "F12"}
            if special not in names:
                raise DesktopError("touche spéciale inconnue")
            self._run_optional(["xdotool", "key"] + modifiers + [names[special]])
        else:
            raise DesktopError("événement d'entrée distant vide")

    def set_volume(self, volume: int, muted: Optional[bool] = None) -> None:
        volume = max(0, min(100, int(volume)))
        if not shutil.which("pactl"):
            raise DesktopError("pactl est requis pour le volume")
        self._run_optional(["pactl", "set-sink-volume", "@DEFAULT_SINK@", f"{volume}%"])
        if muted is not None:
            self._run_optional(["pactl", "set-sink-mute", "@DEFAULT_SINK@", "1" if muted else "0"])

    def run_command(self, command_id: str) -> Dict[str, Any]:
        # Les commandes sont fournies par le manager via configure_commands.
        commands = getattr(self, "commands", {})
        if command_id not in commands:
            raise DesktopError("commande non autorisée")
        command = commands[command_id]
        try:
            result = subprocess.run(command, shell=True, check=False, timeout=30,
                                    capture_output=True, text=True)
            return {"success": result.returncode == 0, "exitCode": result.returncode,
                    "stdout": result.stdout, "stderr": result.stderr}
        except (OSError, subprocess.SubprocessError) as exc:
            return {"success": False, "exitCode": -1, "stdout": "", "stderr": str(exc)}
