package net.infnetwork.snowball.craftov.minestom;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.component.DataComponents;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.Entity;
import net.minestom.server.entity.EntityType;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.metadata.display.AbstractDisplayMeta;
import net.minestom.server.entity.metadata.display.BlockDisplayMeta;
import net.minestom.server.entity.metadata.display.ItemDisplayMeta;
import net.minestom.server.entity.metadata.display.TextDisplayMeta;
import net.minestom.server.instance.block.Block;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;

import java.util.List;

/** Decorations for a private range target. Practice alone moves the hitbox and accepts hits. */
final class RangeVisual implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(RangeVisual.class.getName());
    private static final TextColor GOLD = TextColor.color(0xf2c94c);
    private static final TextColor WHITE = TextColor.color(0xf2f6fa);
    private static final TextColor MINT = TextColor.color(0x66edca);
    private static final TextColor RED = TextColor.color(0xff6868);
    private static final double HINGE = .12;
    // Model x bounds are [5.6, 10.4] in a 16-unit item. The board and vanilla cube span 16.
    private static final double SILHOUETTE_WIDTH = (10.4 - 5.6) / 16;
    private static final List<Double> RESET_LABEL_X = List.of(5.25, 9.75, 14.25);
    private static final List<String> SPEED = List.of("慢速", "中速", "快速");
    private static final List<String> ROW = List.of("近", "中", "远");

    private enum Frame {
        UP(0, 2), TIP(-24, 3), FALL(-90, 3), BOUNCE(-80, 2), FLAT(-90, 2), RISE(6, 8);

        final double radians;
        final int ticks;

        Frame(int degrees, int ticks) {
            this.radians = Math.toRadians(degrees);
            this.ticks = ticks;
        }
    }

    // Only explicit position changes move these displays in the private instance.
    private static final class Part extends Entity {
        Part(EntityType type) {
            super(type);
            setHasPhysics(false);
            setNoGravity(true);
            setSynchronizationTicks(Integer.MAX_VALUE);
        }

        @Override protected void movementTick() {}
    }

    private final Player owner;
    private final int lane;
    private final double width, labelX;
    private final String title;
    private final Entity plate = new Part(EntityType.ITEM_DISPLAY);
    private final Entity base = new Part(EntityType.BLOCK_DISPLAY);
    private final Entity label = new Part(EntityType.TEXT_DISPLAY);
    private final List<Entity> parts = List.of(plate, base, label);
    private final ItemDisplayMeta face = (ItemDisplayMeta) plate.getEntityMeta();
    private final TextDisplayMeta text = (TextDisplayMeta) label.getEntityMeta();
    private boolean packed;
    private Frame frame = Frame.UP;
    private int hits;
    private long seconds, flashUntil, fellAt, resetAt;

    RangeVisual(Player owner, int lane, int row, String name, double width, boolean packed) {
        this.owner = owner;
        this.lane = lane;
        this.width = width;
        labelX = lane == 1 ? RESET_LABEL_X.get(row) : 0;
        this.packed = packed;
        this.title = name + " · " + (lane == 2 ? SPEED : ROW).get(row);
        for (var part : parts) {
            var meta = (AbstractDisplayMeta) part.getEntityMeta();
            meta.setBrightness(15, 15);
            // The moving body already steps every other tick. Display interpolation would trail it.
            meta.setPosRotInterpolationDuration(0);
        }
        var support = (BlockDisplayMeta) base.getEntityMeta();
        support.setBlockState(lane == 0 ? Block.DARK_OAK_PLANKS : Block.POLISHED_BLACKSTONE);
        support.setScale(lane == 0 ? new Vec(.12, 1.2 - width / 2, .12) : new Vec(width, HINGE, .32));
        support.setTranslation(lane == 0 ? new Vec(-.06, 0, -.06) : new Vec(-width / 2, 0, -.16));
        face.setDisplayContext(ItemDisplayMeta.DisplayContext.NONE);
        face.setGlowColorOverride(0xffd678);
        transform(true);
        // Separate the rows in elevation so the three labels in one lane do not stack at spawn.
        text.setBillboardRenderConstraints(AbstractDisplayMeta.BillboardConstraints.VERTICAL);
        text.setScale(new Vec(.85 + .35 * row));
        // Stagger the two deeper moving captions above the offset reset labels.
        double height = lane == 2 && row > 0 ? (row == 1 ? 5.95 : 9.35) : 2.15 + row * (1.1 + .4 * row);
        text.setTranslation(new Vec(0, height, 0));
        text.setBackgroundColor(0x990c1622);
        text.setShadow(true);
        relabel(Guide.RULES.hp);
    }

    void spawn(Pos at) {
        for (var part : parts) part.setInstance(owner.getInstance(), position(part, at)).join();
    }

    private Pos position(Entity part, Pos at) {
        // The original item models have their front on +Z. The client turns item displays by 180°.
        if (part == plate) return at.withYaw(180);
        // Move the label anchor in world space. A billboard-local offset turns with the viewer.
        return part == label ? at.add(labelX, 0, 0) : at;
    }

    void move(Pos at) {
        for (var part : parts) part.teleport(position(part, at));
    }

    private void transform(boolean changeModel) {
        face.setNotifyAboutChanges(false);
        try {
            if (changeModel) {
                var item = packed ? ItemStack.of(Material.PAPER).with(DataComponents.ITEM_MODEL,
                        lane == 0 ? "craftov:fx/target_bullseye" : "craftov:fx/target_silhouette")
                        : ItemStack.of(Material.TARGET);
                face.setItemStack(item);
                if (lane == 0) face.setScale(new Vec(width, width, packed ? 1 : .1));
                else face.setScale(packed ? new Vec(width / SILHOUETTE_WIDTH, 2, 2) : new Vec(width, 1.83, .1));
            }
            // The pack's silhouette pivots at its foot. Vanilla's target block pivots at its centre.
            double offset = packed ? 0 : 1.83 / 2;
            double angle = frame.radians;
            face.setTranslation(lane == 0 ? new Vec(0, 1.2, 0)
                    : new Vec(0, HINGE + offset * Math.cos(angle), offset * Math.sin(angle)));
            face.setLeftRotation(new float[]{(float) Math.sin(angle / 2), 0, 0, (float) Math.cos(angle / 2)});
            face.setTransformationInterpolationDuration(changeModel ? 0 : frame.ticks);
            face.setTransformationInterpolationStartDelta(0);
        } finally {
            face.setNotifyAboutChanges(true);
        }
    }

    // Inputs are processed before Practice.tick. A pack receipt can precede either path.
    private void refreshPack(boolean loaded) {
        if (packed == loaded) return;
        packed = loaded;
        transform(true);
    }

    void hit(long now, double remaining, long deadline, boolean loaded) {
        refreshPack(loaded);
        hits++;
        plate.setGlowing(true);
        flashUntil = now + 3;
        var effect = lane == 0 ? Particle.BLOCK.withBlock(Block.WHITE_WOOL) : Particle.ELECTRIC_SPARK;
        try {
            owner.sendPacket(new ParticlePacket(effect, false, true, plate.getPosition().add(0, 1.2, .12),
                    new Vec(.08, .08, .04), .12f, 6));
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.DEBUG, "Could not show range particles", error);
        }
        sound(packed ? (lane == 0 ? "craftov:impact.wood" : "craftov:impact.metal")
                : (lane == 0 ? "minecraft:block.wood.hit" : "minecraft:block.metal.hit"), 1f);
        if (deadline > now) {
            fellAt = now;
            resetAt = deadline;
            seconds = Math.ceilDiv(deadline - now, 20);
            change(Frame.TIP);
        }
        relabel(remaining);
    }

    void tick(long now, boolean loaded) {
        refreshPack(loaded);
        if (flashUntil != 0 && now >= flashUntil) {
            flashUntil = 0;
            plate.setGlowing(false);
        }
        if (resetAt == 0) return;
        long left = resetAt - now;
        if (left <= 0) {
            resetAt = 0;
            hits = 0;
            change(Frame.UP);
            relabel(Guide.RULES.hp);
            return;
        }
        // Start the rise inside the existing timeout. Never add a second untargetable interval.
        long age = now - fellAt;
        Frame next = left <= 8 ? Frame.RISE : age < 3 ? Frame.TIP : age < 6 ? Frame.FALL
                : age < 8 ? Frame.BOUNCE : Frame.FLAT;
        long count = Math.ceilDiv(left, 20);
        boolean update = count != seconds || next == Frame.RISE && frame != next;
        seconds = count;
        change(next);
        if (update) relabel(0);
    }

    private void change(Frame next) {
        if (frame == next) return;
        frame = next;
        transform(false);
        switch (frame) {
            case TIP -> sound("minecraft:block.iron_trapdoor.close", .7f);
            case BOUNCE -> sound("minecraft:block.anvil.land", 1.9f);
            case RISE -> sound("minecraft:block.piston.extend", 1.3f);
            default -> { }
        }
    }

    private void relabel(double remaining) {
        Component value;
        if (lane != 1) {
            value = Component.text("命中 " + hits + " 次", MINT);
        } else if (resetAt != 0) {
            value = Component.text(hits + " 次 · " + (frame == Frame.RISE ? "复位中" : seconds + " 秒复位"), GOLD);
        } else {
            int max = Guide.RULES.hp;
            int fill = Math.clamp((int) Math.ceil(remaining * 12 / max), 0, 12);
            var color = remaining > max * .6 ? MINT : remaining > max * .3 ? GOLD : RED;
            value = Component.text("|".repeat(fill), color)
                    .append(Component.text("|".repeat(12 - fill), TextColor.color(0x536475)))
                    .append(Component.text(" " + (int) Math.ceil(remaining) + "/" + max, WHITE));
        }
        text.setText(Component.text(title, WHITE).appendNewline().append(value));
    }

    private void sound(String key, float pitch) {
        // The last row is beyond vanilla's normal attenuation radius. Keep its direction audible.
        var ear = owner.getPosition().add(0, owner.getEyeHeight(), 0);
        var delta = plate.getPosition().sub(ear).asVec();
        try {
            owner.playSound(Sound.sound(Key.key(key), Sound.Source.BLOCK, .6f, pitch),
                    delta.lengthSquared() <= 64 ? plate.getPosition() : ear.add(delta.normalize().mul(8)));
        } catch (RuntimeException error) {
            LOG.log(System.Logger.Level.DEBUG, "Could not play range sound", error);
        }
    }

    @Override public void close() {
        for (var part : parts) if (!part.isRemoved()) part.remove();
    }
}
