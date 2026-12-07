package net.infnetwork.snowball.craftov.cosmetic;

/**
 * One knife skin from skins.yml: the knife (item id) it is for, its two-character name, a line of
 * lore and its default price in 点券 (config.yml skins.prices.&lt;id&gt; overrides it).
 */
/** {@code price} in 点券; {@code coins} in 块币 when the skin is sold for those instead (0: it is not). */
public record SkinDef(String id, String knife, String name, String lore, long price, long coins) {

    /** The item definition the resource pack has for it (tools/art/build.py, build_knife_skins). */
    public String model() {
        return SkinService.MODEL_PREFIX + id;
    }
}
