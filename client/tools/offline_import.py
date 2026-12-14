"""Use the launcher importer only for a verified local test pack in a fresh directory."""
import os
import socket
from unittest.mock import patch


def require(ok, detail):
    if not ok:
        raise RuntimeError(detail)


def install(root, source, imported, mc, loader, version, originals):
    # Use the same importer as event_client, with no downloads or real launcher profile.
    def offline(*args, **kwargs):
        raise AssertionError('Unexpected network or dependency request')

    imported.mkdir()
    copy = root / source.name
    with copy.open('xb') as out:
        out.write(source.read_bytes())
    with patch.dict(os.environ, {'HOME': str(root)}), patch.object(socket, 'getaddrinfo', offline), \
            patch.object(socket.socket, 'connect', offline), patch.object(socket.socket, 'connect_ex', offline):
        import minecraft_launcher_lib as launcher
        mrpack = launcher.mrpack
        info = mrpack.get_mrpack_information(copy)
        require(info['versionId'] == version and info['minecraftVersion'] == mc and not info['optionalFiles'], info)
        expected = launcher.mod_loader.get_mod_loader('fabric').get_installed_version(mc, loader)
        selected = mrpack.get_mrpack_launch_version(copy)
        require(selected == expected == f'fabric-loader-{loader}-{mc}', selected)
        with patch.object(mrpack, 'download_file', offline), patch.object(mrpack, 'install_minecraft_version', offline):
            mrpack.install_mrpack(copy, root / 'empty-runtime', imported,
                                  mrpack_install_options={'skipDependenciesInstall': True})
    got = {f.relative_to(imported).as_posix(): f.read_bytes() for f in imported.rglob('*') if f.is_file()}
    require(got == originals, 'Importer did not install the exact local mods')
    print('PASS minecraft-launcher-lib import ·', selected, '· two original JARs')
