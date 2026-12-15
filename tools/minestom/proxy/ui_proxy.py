"""Disposable, loopback-only ViaVersion bridge shared by the vanilla UI scenarios."""
import hashlib
import shutil


def proxy_command(folder, inputs, backend, proxy_port):
    velocity, via = inputs / 'velocity-4.4.0-1.jar', inputs / 'ViaVersion-5.13.0.jar'
    for jar, expected in [(velocity, '4a0961a649e969fb900b34402d4433dc8dc6e76b17f3b0b8e6c6f984e421c7ea'),
                          (via, 'ee701c51831df6a3e448fcbd25524c44a91fda0f5ce43b05cc4fe384c44f0c6f')]:
        if hashlib.sha256(jar.read_bytes()).hexdigest() != expected:
            raise ValueError(f'Unexpected local dependency {jar}')
    plugins = folder / 'plugins'
    (plugins / 'viaversion').mkdir(parents=True)
    shutil.copyfile(via, plugins / via.name)
    (plugins / 'viaversion/config.yml').write_text('checkforupdates: false\nvelocity-ping-interval: -1\n'
                                                 'velocity-ping-save: false\nvelocity-servers:\n  local: 774\n')
    (plugins / 'bStats').mkdir()
    (plugins / 'bStats/config.txt').write_text('enabled=false\n')
    (folder / 'velocity.toml').write_text(f'''config-version = "2.9"
bind = "127.0.0.1:{proxy_port}"
online-mode = false
force-key-authentication = false
player-info-forwarding-mode = "NONE"
[servers]
local = "127.0.0.1:{backend}"
try = ["local"]
[forced-hosts]
[query]
enabled = false
[metrics]
enabled = false
''')
    return ['-Dterminal.jline=false', '-Dterminal.ansi=false', '-jar', velocity]


def sandbox(*ports):
    allowed = ' '.join(f'(remote ip "localhost:{port}")' for port in ports)
    policy = '(version 1)(allow default)(deny network-outbound (remote ip "*:*"))'
    if allowed:
        policy += f'(allow network-outbound {allowed})'
    return policy + '(deny network-inbound (local ip "*:*"))(allow network-inbound (local ip "localhost:*"))'
