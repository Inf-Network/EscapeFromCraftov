package net.infnetwork.snowball.craftov.map;

import java.util.List;

/**
 * Immutable description of a raid map. Coordinates are in the template world.
 *
 * @param test    a test map (the proving ground): only players with test access (test.enabled or
 *                craftov.admin) can see or queue for it
 * @param enabled published: listed on the deploy screen and open for matchmaking. A map the editor
 *                has saved but nobody has published yet is not (files without the key are)
 * @param tiers   the difficulties (config.yml tier ids) the map is played at, in the order given;
 *                empty for every one. A hard map keeps its easiest tier out of the deploy screen
 *                and the queue
 * @param aiGear  added to the difficulty's soldier gear (config.yml ai-gear: guns, armour and
 *                ammunition, at most 3) on this map, so a hard map's soldiers carry what a harder
 *                difficulty would give them
 */
public record MapDef(
        String id,
        String name,
        String description,
        String template,
        int raidSeconds,
        Pos camera,
        List<SpawnDef> spawns,
        List<ExtractDef> extracts,
        List<ContainerDef> containers,
        List<AiDef> ai,
        List<BossDef> bosses,
        List<DoorDef> doors,
        List<SwitchDef> switches,
        double minX, double minZ, double maxX, double maxZ,
        String timeOfDay,
        boolean test,
        boolean enabled,
        List<String> tiers,
        int aiGear
) {
    public MapDef {
        tiers = List.copyOf(tiers);
        aiGear = Math.max(0, aiGear);
    }

    /** A map open at every difficulty, its soldiers geared as the difficulty says (most maps). */
    public MapDef(String id, String name, String description, String template, int raidSeconds, Pos camera,
                  List<SpawnDef> spawns, List<ExtractDef> extracts, List<ContainerDef> containers, List<AiDef> ai,
                  List<BossDef> bosses, List<DoorDef> doors, List<SwitchDef> switches, double minX, double minZ,
                  double maxX, double maxZ, String timeOfDay, boolean test, boolean enabled) {
        this(id, name, description, template, raidSeconds, camera, spawns, extracts, containers, ai, bosses, doors, switches,
                minX, minZ, maxX, maxZ, timeOfDay, test, enabled, List.of(), 0);
    }

    /** Whether the map is played at this difficulty (tier id): it lists it, or lists none. */
    public boolean allows(String tier) {
        return tiers.isEmpty() || tiers.contains(tier);
    }

    public record SpawnDef(int group, Pos pos) {
    }

    /**
     * @param opensAt  seconds after raid start (TIMED)
     * @param closesAt seconds after raid start, 0 = never (TIMED)
     * @param chance   probability the extract is available in a given raid
     */
    public record ExtractDef(String id, String name, Pos pos, double radius, ExtractType type, int seconds,
                             long cost, int opensAt, int closesAt, String switchId, int capacity, double chance) {
    }

    /** @param tier loot quality boost 0..2 for hot zones */
    public record ContainerDef(String type, Pos pos, int tier) {
    }

    public record AiDef(Pos pos, int count, double radius, String kind) {
    }

    public record BossDef(String id, String name, Pos pos, int guards, double chance, int delaySeconds) {
    }

    public record DoorDef(String lock, Pos pos) {
    }

    public record SwitchDef(String id, String name, Pos pos, int activeSeconds) {
    }

    /**
     * The training ground: never listed or queued, only entered alone as a training raid
     * (TrainingService). It is a test map as well, so nothing else that skips test maps counts it.
     */
    public boolean training() {
        return id.equals(net.infnetwork.snowball.craftov.map.gen.TrainingGroundGenerator.ID);
    }

    public boolean inside(double x, double z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    public MapDef withEnabled(boolean enabled) {
        return new MapDef(id, name, description, template, raidSeconds, camera, spawns, extracts, containers, ai, bosses,
                doors, switches, minX, minZ, maxX, maxZ, timeOfDay, test, enabled, tiers, aiGear);
    }
}
