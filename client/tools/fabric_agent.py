"""Bridge the screenshot agent into the Fabric class loader for local test clients."""
import json
import shutil
import zipfile


def prepare(shots, root):
    # Fabric loads GLFW in Knot. Install the transformer in premain but start the screenshot
    # socket alongside Hooks in Knot, so the two halves share their frame and input queues.
    target = root / 'bridge'
    target.mkdir(exist_ok=True)
    for src in shots.AGENT_SRC.glob('*.java'):
        body = src.read_text()
        if src.name == 'Agent.java':
            body = body.replace('inst.addTransformer(new Patcher());', '').replace(
                'Properties config = new Properties();', '''if (inst != null) {
            System.setProperty("inf.shots", arg);
            inst.addTransformer(new Patcher());
            return;
        }
        Properties config = new Properties();''')
        elif src.name == 'Hooks.java':
            body = body.replace('public final class Hooks {', '''public final class Hooks {
        static {
            try { Agent.premain(System.getProperty("inf.shots"), null); }
            catch (java.io.IOException e) { throw new IllegalStateException(e); }
        }''')
        (target / src.name).write_text(body)
    shots.AGENT_SRC = target
    shots.AGENT_DIR = root / 'fabric-agent'
    build = shots.build_agent

    def bridge(cfg):
        agent = build(cfg)
        mod = shots.GAME_DIR / 'mods/shots-bridge.jar'
        shutil.copyfile(agent, mod)
        with zipfile.ZipFile(mod, 'a') as jar:
            jar.writestr('fabric.mod.json', json.dumps(dict(schemaVersion=1, id='shots_bridge',
                                                         version='1.0.0', environment='client')))
        return agent

    shots.build_agent = bridge
