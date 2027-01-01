"""Interface GTK 3 native pour Linux Mint Cinnamon."""
from __future__ import annotations

import os
import subprocess
from pathlib import Path
from typing import Any, Dict, Optional

import gi
gi.require_version("Gtk", "3.0")
from gi.repository import GLib, Gdk, Gtk

from .manager import ConnectManager
from .store import DeviceRecord


class MintConnectWindow:
    def __init__(self, manager: ConnectManager, on_quit=None):
        self.manager = manager
        self.on_quit = on_quit or Gtk.main_quit
        self.selected_id: Optional[str] = None
        self._updating_clipboard = False
        self.window = Gtk.Window(title="Mint Connect")
        self.window.set_default_size(720, 480)
        self.window.set_icon_name("mint-connect")
        self.window.connect("delete-event", self._close)
        self.manager.add_listener(self._on_manager_event)
        self._build_ui()
        self._build_tray()
        self._watch_clipboard()
        self.refresh_devices()

    def _build_ui(self) -> None:
        root = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=12)
        root.set_border_width(12)
        header = Gtk.HeaderBar(title="Mint Connect", subtitle="Connexions locales sécurisées · open source GPLv3")
        header.set_show_close_button(True)
        self.window.set_titlebar(header)

        self.status_label = Gtk.Label(label="Recherche d'appareils…", xalign=0)
        root.pack_start(self.status_label, False, False, 0)
        self.progress = Gtk.ProgressBar()
        self.progress.set_show_text(True)
        self.progress.hide()
        root.pack_start(self.progress, False, False, 0)

        self.device_list = Gtk.ListBox()
        self.device_list.set_selection_mode(Gtk.SelectionMode.SINGLE)
        self.device_list.connect("row-selected", self._row_selected)
        scroll = Gtk.ScrolledWindow()
        scroll.set_policy(Gtk.PolicyType.AUTOMATIC, Gtk.PolicyType.AUTOMATIC)
        scroll.add(self.device_list)
        root.pack_start(scroll, True, True, 0)

        buttons = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        for label, callback in (
            ("Associer", self._pair_selected),
            ("Autorisations", self._permissions),
            ("Fichiers", self._send_files),
            ("Ping", self._ping_selected),
            ("Paramètres", self._settings),
        ):
            button = Gtk.Button(label=label)
            button.connect("clicked", lambda _button, cb=callback: cb())
            buttons.pack_start(button, True, True, 0)
        root.pack_start(buttons, False, False, 0)

        media = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=6)
        self.media_label = Gtk.Label(label="Multimédia", xalign=0)
        media.pack_start(self.media_label, True, True, 0)
        for label, action in (("⏮", "Previous"), ("▶/⏸", "PlayPause"), ("⏭", "Next")):
            button = Gtk.Button(label=label)
            button.connect("clicked", lambda _button, a=action: self.manager.media_action(a, self.selected_id))
            media.pack_start(button, False, False, 0)
        root.pack_start(media, False, False, 0)
        root.pack_start(Gtk.Label(label="Projet open source — licence GNU GPLv3", xalign=0), False, False, 0)
        self.window.add(root)
        self.window.show_all()

    def _build_tray(self) -> None:
        try:
            import gi
            gi.require_version("AyatanaAppIndicator3", "0.1")
            from gi.repository import AyatanaAppIndicator3 as AppIndicator
            self.tray = AppIndicator.Indicator.new(
                "mint-connect", "mint-connect", AppIndicator.IndicatorCategory.APPLICATION_STATUS
            )
            self.tray.set_status(AppIndicator.IndicatorStatus.ACTIVE)
            self.tray.set_title("Mint Connect")
            menu = Gtk.Menu()
            show = Gtk.MenuItem(label="Afficher Mint Connect")
            show.connect("activate", lambda _item: self.window.present())
            quit_item = Gtk.MenuItem(label="Quitter")
            quit_item.connect("activate", lambda _item: self.on_quit())
            menu.append(show)
            menu.append(quit_item)
            menu.show_all()
            self.tray.set_menu(menu)
        except (ImportError, ValueError):
            # certain installations minimales n'ont pas l'appindicator
            self.tray = None

    def _watch_clipboard(self) -> None:
        try:
            clipboard = Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD)
            clipboard.connect("owner-change", self._clipboard_changed)
        except Exception:
            pass

    def _clipboard_changed(self, _clipboard, _event) -> None:
        if self._updating_clipboard:
            return
        try:
            text = Gtk.Clipboard.get(Gdk.SELECTION_CLIPBOARD).wait_for_text()
            if text:
                self._updating_clipboard = True
                self.manager.clipboard_changed(text, self.selected_id)
        except Exception:
            pass
        finally:
            self._updating_clipboard = False

    def _on_manager_event(self, event: str, data: Dict[str, Any]) -> None:
        if event == "pair_request":
            GLib.idle_add(self._show_pair_request, data)
        elif event == "pair_request_sent":
            GLib.idle_add(self._show_outgoing_pair, data)
        elif event in {"error", "connection_error", "file_error"}:
            GLib.idle_add(self._show_error, str(data.get("error", "Erreur réseau")))
            if event == "file_error":
                GLib.idle_add(self._update_progress, event, data)
        elif event in {"file_sending", "file_progress", "file_received", "file_sent"}:
            GLib.idle_add(self._update_progress, event, data)
        elif event == "media":
            GLib.idle_add(self._update_media, data)
        elif event in {"connected", "disconnected", "discovered", "paired", "unpaired", "battery"}:
            GLib.idle_add(self.refresh_devices)
        elif event == "clipboard_received":
            # Le presse-papiers a déjà été appliqué par l'adaptateur.
            self._updating_clipboard = True
            GLib.idle_add(self._reset_clipboard_guard)
        elif event == "find_phone":
            GLib.idle_add(self._show_error, "Une demande de recherche du téléphone a été reçue.")

    def _update_progress(self, event: str, data: Dict[str, Any]) -> bool:
        if event in {"file_sending", "file_progress"}:
            total = max(1, int(data.get("total", data.get("size", 1))))
            sent = int(data.get("sent", 0))
            self.progress.show()
            self.progress.set_fraction(min(1.0, sent / total))
            self.progress.set_text(f"{data.get('filename', 'Fichier')} — {sent}/{total} octets")
        elif event in {"file_received", "file_sent"}:
            self.progress.show()
            self.progress.set_fraction(1.0)
            self.progress.set_text(f"{data.get('filename', 'Fichier')} — terminé")
        elif event == "file_error":
            self.progress.set_text(f"Transfert interrompu : {data.get('error', 'erreur')}")
        return False

    def _update_media(self, data: Dict[str, Any]) -> bool:
        body = data.get("body", {})
        players = body.get("players", [])
        if players:
            current = players[0]
            title = current.get("title") or current.get("player", "Lecteur")
            artist = current.get("artist", "")
            self.media_label.set_text(f"{title}" + (f" — {artist}" if artist else ""))
        return False

    def _reset_clipboard_guard(self) -> bool:
        self._updating_clipboard = False
        return False

    def _show_error(self, message: str) -> bool:
        dialog = Gtk.MessageDialog(transient_for=self.window, modal=True,
                                   message_type=Gtk.MessageType.ERROR, buttons=Gtk.ButtonsType.CLOSE,
                                   text=message)
        dialog.run()
        dialog.destroy()
        return False

    def _show_pair_request(self, data: Dict[str, Any]) -> bool:
        device_id = data["deviceId"]
        dialog = Gtk.MessageDialog(transient_for=self.window, modal=True,
                                   message_type=Gtk.MessageType.QUESTION,
                                   buttons=Gtk.ButtonsType.NONE,
                                   text=f"Associer avec ”{data.get('name', 'Appareil')}” ?")
        dialog.format_secondary_text(
            f"Vérifiez ce code sur les deux appareils : {data.get('verificationCode', '--------')}\n\n"
            "Seuls les appareils que vous avez validés seront autorisés."
        )
        dialog.add_buttons("Refuser", Gtk.ResponseType.REJECT, "Associer", Gtk.ResponseType.ACCEPT)
        response = dialog.run()
        dialog.destroy()
        if response == Gtk.ResponseType.ACCEPT:
            try:
                self.manager.accept_pair(device_id, int(data["timestamp"]))
            except Exception as exc:
                self._show_error(str(exc))
        else:
            self.manager.reject_pair(device_id)
        return False

    def _show_outgoing_pair(self, data: Dict[str, Any]) -> bool:
        device_id = data["deviceId"]
        dialog = Gtk.MessageDialog(transient_for=self.window, modal=True,
                                   message_type=Gtk.MessageType.QUESTION,
                                   buttons=Gtk.ButtonsType.NONE,
                                   text="Vérifiez le code avant d’associer")
        dialog.format_secondary_text(
            f"Code : {data.get('verificationCode', '--------')}\n"
            f"Empreinte : {data.get('fingerprint', '')}\n\n"
            "Confirmez uniquement si le code correspond sur les deux appareils."
        )
        dialog.add_buttons("Annuler", Gtk.ResponseType.REJECT,
                           "J’ai vérifié le code", Gtk.ResponseType.ACCEPT)
        response = dialog.run()
        dialog.destroy()
        try:
            if response == Gtk.ResponseType.ACCEPT:
                self.manager.confirm_pair(device_id)
            else:
                self.manager.cancel_pair_request(device_id)
        except Exception as exc:
            self._show_error(str(exc))
        return False

    def _row_selected(self, listbox: Gtk.ListBox, row: Optional[Gtk.ListBoxRow]) -> None:
        self.selected_id = row.device_id if row is not None and hasattr(row, "device_id") else None

    def refresh_devices(self) -> bool:
        selected = self.selected_id
        for child in self.device_list.get_children():
            self.device_list.remove(child)
        devices = self.manager.store.all()
        if not devices:
            label = Gtk.Label(label="Aucun appareil détecté. Gardez les deux appareils sur le même réseau.")
            label.set_margin_top(24)
            label.set_margin_bottom(24)
            self.device_list.add(label)
        for record in devices:
            row = Gtk.ListBoxRow()
            row.device_id = record.device_id
            box = Gtk.Box(orientation=Gtk.Orientation.HORIZONTAL, spacing=12)
            box.set_border_width(10)
            icon = Gtk.Image.new_from_icon_name("phone" if record.device_type == "phone" else "computer", Gtk.IconSize.DIALOG)
            box.pack_start(icon, False, False, 0)
            labels = Gtk.Box(orientation=Gtk.Orientation.VERTICAL, spacing=2)
            state = "Associé" if record.paired else "Non associé"
            labels.pack_start(Gtk.Label(label=record.name, xalign=0), False, False, 0)
            labels.pack_start(Gtk.Label(label=f"{state} · {record.address or 'réseau local'}", xalign=0), False, False, 0)
            box.pack_start(labels, True, True, 0)
            row.add(box)
            self.device_list.add(row)
            if record.device_id == selected:
                row.set_state_flags(Gtk.StateFlags.SELECTED, True)
        self.device_list.show_all()
        paired = sum(1 for item in devices if item.paired)
        self.status_label.set_text(f"{len(devices)} appareil(s) détecté(s) · {paired} associé(s) · TLS local")
        return False

    def _selected_record(self) -> Optional[DeviceRecord]:
        if not self.selected_id:
            return None
        return self.manager.store.get(self.selected_id)

    def _pair_selected(self, _button=None) -> None:
        record = self._selected_record()
        if not record:
            return
        try:
            if record.paired:
                self.manager.unpair(record.device_id)
            else:
                self.manager.request_pair(record.device_id)
        except Exception as exc:
            self._show_error(str(exc))
        self.refresh_devices()

    def _ping_selected(self, _button=None) -> None:
        if self.selected_id:
            self.manager.ping(self.selected_id)

    def _permissions(self, _button=None) -> None:
        record = self._selected_record()
        if not record:
            self._show_error("Sélectionnez un appareil.")
            return
        plugins = [
            ("clipboard", "Presse-papiers"), ("notification", "Notifications"),
            ("file", "Transferts de fichiers"), ("media", "Multimédia"),
            ("remote", "Souris et clavier"), ("volume", "Volume"),
            ("command", "Commandes configurées"),
        ]
        dialog = Gtk.Dialog(title=f"Autorisations — {record.name}", transient_for=self.window, modal=True)
        dialog.add_buttons("Fermer", Gtk.ResponseType.CLOSE)
        area = dialog.get_content_area()
        area.set_border_width(12)
        area.set_spacing(6)
        checks = {}
        for plugin, label in plugins:
            check = Gtk.CheckButton(label=label)
            check.set_active(plugin not in record.disabled_plugins)
            checks[plugin] = check
            area.pack_start(check, False, False, 0)
        area.show_all()
        dialog.run()
        disabled = [plugin for plugin, check in checks.items() if not check.get_active()]
        try:
            self.manager.set_device_permissions(record.device_id, disabled)
        except (KeyError, ValueError) as exc:
            self._show_error(str(exc))
        dialog.destroy()
        self.refresh_devices()

    def _send_files(self, _button=None) -> None:
        record = self._selected_record()
        if not record or not record.paired:
            self._show_error("Sélectionnez un appareil associé.")
            return
        dialog = Gtk.FileChooserDialog(title="Envoyer des fichiers", transient_for=self.window,
                                       action=Gtk.FileChooserAction.OPEN)
        dialog.add_buttons("Annuler", Gtk.ResponseType.CANCEL, "Envoyer", Gtk.ResponseType.ACCEPT)
        dialog.set_select_multiple(True)
        if dialog.run() == Gtk.ResponseType.ACCEPT:
            try:
                self.manager.send_files(record.device_id, dialog.get_filenames())
            except Exception as exc:
                self._show_error(str(exc))
        dialog.destroy()

    def _settings(self, _button=None) -> None:
        dialog = Gtk.Dialog(title="Paramètres Mint Connect", transient_for=self.window, modal=True)
        dialog.add_buttons("Fermer", Gtk.ResponseType.CLOSE)
        area = dialog.get_content_area()
        area.set_border_width(12)
        area.set_spacing(8)
        keys = [
            ("clipboard_enabled", "Synchroniser le presse-papiers"),
            ("notifications_enabled", "Afficher les notifications"),
            ("receive_files", "Accepter les fichiers"),
            ("remote_input_enabled", "Autoriser la souris et le clavier à distance"),
            ("commands_enabled", "Autoriser les commandes configurées"),
            ("autostart", "Démarrer avec Cinnamon"),
        ]
        checks = {}
        for key, label in keys:
            check = Gtk.CheckButton(label=label)
            check.set_active(bool(self.manager.settings.get(key)))
            checks[key] = check
            area.pack_start(check, False, False, 0)
        directory = Gtk.FileChooserButton(title="Dossier de réception", action=Gtk.FileChooserAction.SELECT_FOLDER)
        directory.set_current_folder(str(self.manager.settings.download_directory()))
        area.pack_start(Gtk.Label(label="Dossier de réception des fichiers", xalign=0), False, False, 0)
        area.pack_start(directory, False, False, 0)
        area.show_all()
        dialog.run()
        for key, check in checks.items():
            self.manager.settings.set(key, check.get_active())
        if directory.get_filename():
            self.manager.settings.set("download_directory", directory.get_filename())
        self._update_autostart(bool(checks["autostart"].get_active()))
        dialog.destroy()

    def _update_autostart(self, enabled: bool) -> None:
        autostart = Path.home() / ".config" / "autostart"
        target = autostart / "mint-connect.desktop"
        if enabled:
            autostart.mkdir(parents=True, exist_ok=True)
            target.write_text(
                "[Desktop Entry]\nType=Application\nName=Mint Connect\n"
                "Exec=mint-connect --minimized\nIcon=mint-connect\nX-GNOME-Autostart-enabled=true\n",
                encoding="utf-8",
            )
        elif target.exists():
            target.unlink()

    def _close(self, *_args) -> bool:
        self.manager.stop()
        self.on_quit()
        return False

    def run(self) -> None:
        Gtk.main()
