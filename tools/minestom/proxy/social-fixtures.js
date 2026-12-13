// Build throwaway test endpoints only in the private run directory. Never package them with Craftov.
const { execFileSync } = require('node:child_process')
const path = require('node:path')
const fs = require('node:fs')

// The real Meta depends on UniversalAuth. Implement just the Hello / State exchange for these users.
const meta = `package fixture;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import java.io.*;
public final class NickFixture {
  @Subscribe public void receive(PluginMessageEvent event) throws IOException {
    var channel = MinecraftChannelIdentifier.from("meta:bridge");
    if (!channel.equals(event.getIdentifier()) || !(event.getSource() instanceof ServerConnection server)
        || !server.getServerInfo().getName().equals("craftov-test")) return;
    event.setResult(PluginMessageEvent.ForwardResult.handled());
    var in = new DataInputStream(new ByteArrayInputStream(event.getData()));
    if (in.available() != 9 || in.readUnsignedByte() != 1) return;
    String name = server.getPlayer().getUsername();
    var bytes = new ByteArrayOutputStream();
    var out = new DataOutputStream(bytes);
    out.writeByte(129);
    out.writeLong(in.readLong());
    out.writeUTF(name);
    out.writeUTF("Nick" + name);
    out.writeUTF("");
    out.writeBoolean(false);
    server.sendPluginMessage(channel, bytes.toByteArray());
  }
}`

// A second real Minestom connection carries independent Skyblock-format channel frames via TrChat.
const peer = `import net.minestom.server.*;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.instance.block.Block;
import net.minestom.server.event.player.*;
import java.io.*;
import java.nio.file.*;
import java.util.Base64;
public class SocialPeer {
  public static void main(String[] args) throws Exception {
    var host = MinecraftServer.init(new Auth.Velocity(Files.readString(Path.of(System.getenv("CRAFTOV_FORWARDING_FILE")))));
    var world = MinecraftServer.getInstanceManager().createInstanceContainer();
    world.setGenerator(unit -> unit.modifier().fillHeight(63, 64, Block.STONE));
    var events = MinecraftServer.getGlobalEventHandler();
    events.addListener(AsyncPlayerConfigurationEvent.class, event -> {
      event.setSpawningInstance(world);
      event.getPlayer().setRespawnPoint(new Pos(0.5,64,0.5));
    });
    events.addListener(PlayerSpawnEvent.class, event -> event.getPlayer().sendMessage("SOCIAL-PEER"));
    events.addListener(PlayerDisconnectEvent.class, event -> {
      var player = event.getPlayer();
      boolean before = player.getInstance() == world;
      MinecraftServer.getSchedulerManager().scheduleNextTick(() ->
          System.out.println("PEER LOGOUT sameWorldAtEvent=" + before + " sameWorldNextTick=" + (player.getInstance() == world)));
    });
    events.addListener(PlayerPluginMessageEvent.class, event -> {
      if (event.getIdentifier().equals("trchat:server"))
        System.out.println("FRAME " + Base64.getEncoder().encodeToString(event.getMessage()));
    });
    host.start("127.0.0.1", Integer.parseInt(args[0]));
    System.out.println("PEER READY");
    var input = new BufferedReader(new InputStreamReader(System.in));
    for (String line; (line = input.readLine()) != null && !line.equals("stop");) {
      byte[] frame = Base64.getDecoder().decode(line);
      MinecraftServer.getSchedulerManager().scheduleNextTick(() -> world.getPlayers().iterator().next().sendPluginMessage("trchat:proxy", frame));
    }
    MinecraftServer.stopCleanly();
  }
}`

module.exports = function fixtures (run, velocity, lib, withMeta) {
  const dir = path.join(run, 'fixtures')
  fs.mkdirSync(dir)
  function compile (name, code, cp) {
    fs.writeFileSync(path.join(dir, name + '.java'), code, { flag: 'wx' })
    execFileSync('javac', ['-J-Djava.awt.headless=true', '-proc:none', '-cp', cp, '-d', '.', name + '.java'], { cwd: dir })
  }
  compile('SocialPeer', peer, lib + '/*')
  if (withMeta) {
    compile('NickFixture', meta, velocity)
    fs.writeFileSync(path.join(dir, 'velocity-plugin.json'), JSON.stringify({
      id: 'social-nick-fixture', name: 'SocialNickFixture', version: '1', main: 'fixture.NickFixture'
    }))
    execFileSync('jar', ['-J-Djava.awt.headless=true', 'cf', '../proxy/plugins/NickFixture.jar', 'velocity-plugin.json', 'fixture'], { cwd: dir })
  }
  return dir
}
