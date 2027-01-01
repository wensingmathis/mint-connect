"""Point d'entrée de Mint Connect."""
from __future__ import annotations

import argparse
import json
import os
import threading
import time
from pathlib import Path

from .crypto import load_or_create_identity
from .desktop import GtkDesktopAdapter
from .manager import ConnectManager
from .store import DeviceStore, SettingsStore


def _config_directory(value: str | None) -> Path:
    if value:
        return Path(value).expanduser()
    return Path(os.environ.get("XDG_CONFIG_HOME", Path.home() / ".config")) / "mint-connect"


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(prog="mint-connect", description="Connexions locales Android ↔ Linux Mint")
    parser.add_argument("--config-dir", help="dossier de configuration (pour les tests)")
    parser.add_argument("--headless", action="store_true", help="réseau sans interface graphique")
    parser.add_argument("--minimized", action="store_true", help="démarrer réduit dans la zone de notification")
    parser.add_argument("--debug", action="store_true", help="afficher les événements réseau")
    parser.add_argument("--tcp-port", type=int, help="port TCP d'écoute (0 pour un port libre)")
    parser.add_argument("--udp-port", type=int, help="port UDP de découverte (0 pour un port libre)")
    parser.add_argument("--no-discovery", action="store_true", help="désactiver la découverte UDP")
    args = parser.parse_args(argv)
    config = _config_directory(args.config_dir)
    config.mkdir(parents=True, exist_ok=True, mode=0o700)
    identity = load_or_create_identity(config / "identity", name="Linux Mint", device_type="desktop")
    store = DeviceStore(config / "devices.json")
    settings = SettingsStore(config / "settings.json")
    desktop = None if args.headless else GtkDesktopAdapter()
    tcp_port = args.tcp_port if args.tcp_port is not None else int(settings.get("tcp_port"))
    udp_port = args.udp_port if args.udp_port is not None else int(settings.get("udp_port"))
    if not 0 <= tcp_port <= 65535 or not 0 <= udp_port <= 65535:
        parser.error("les ports doivent être compris entre 0 et 65535")
    manager = ConnectManager(identity, store, settings, desktop=desktop,
                             tcp_port=tcp_port, udp_port=udp_port,
                             discovery=not args.no_discovery)
    commands_path = config / "commands.json"
    if commands_path.exists():
        try:
            commands = json.loads(commands_path.read_text(encoding="utf-8"))
            if isinstance(commands, dict):
                manager.desktop.commands = commands
        except (OSError, ValueError) as exc:
            print(f"Commandes ignorées: {exc}")
    if args.debug:
        manager.add_listener(lambda event, data: print(f"{event}: {data}"))
    manager.start()
    media_stop = threading.Event()
    def media_loop() -> None:
        while not media_stop.wait(5):
            manager.publish_media_state()
    media_thread = threading.Thread(target=media_loop, name="mint-connect-media", daemon=True)
    media_thread.start()
    print(f"Mint Connect {identity.name} — TCP {manager.tcp_port}, UDP {manager.udp_port}")
    try:
        if args.headless:
            while True:
                time.sleep(3600)
        else:
            from .gui import MintConnectWindow
            window = MintConnectWindow(manager)
            if args.minimized:
                window.window.hide()
            window.run()
    except KeyboardInterrupt:
        pass
    finally:
        media_stop.set()
        media_thread.join(timeout=1)
        manager.stop()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
