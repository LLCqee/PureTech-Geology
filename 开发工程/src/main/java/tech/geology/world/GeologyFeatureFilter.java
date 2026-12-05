package tech.geology.world;

import java.util.Set;
import net.minecraft.resources.ResourceLocation;

public final class GeologyFeatureFilter {
    private static final Set<String> VANILLA = Set.of(
        "ore_coal_upper", "ore_coal_lower", "ore_copper", "ore_copper_large",
        "ore_iron_upper", "ore_iron_middle", "ore_iron_small", "ore_gold", "ore_gold_lower", "ore_gold_extra",
        "ore_redstone", "ore_redstone_lower", "ore_granite_upper", "ore_granite_lower",
        "ore_diorite_upper", "ore_diorite_lower", "ore_andesite_upper", "ore_andesite_lower",
        "ore_tuff", "amethyst_geode"
    );
    private static final Set<String> CREATE = Set.of("zinc_ore", "striated_ores_overworld");

    private GeologyFeatureFilter() {}

    public static boolean suppresses(ResourceLocation id, int rules) {
        return switch (id.getNamespace()) {
            case "minecraft" -> VANILLA.contains(id.getPath()) || rules >= 7 && replacesVanillaGeneration(id.getPath());
            case "create" -> CREATE.contains(id.getPath());
            default -> false;
        };
    }

    private static boolean replacesVanillaGeneration(String path) {
        return path.startsWith("ore_diamond") || path.startsWith("ore_lapis") || path.startsWith("ore_emerald")
            || path.equals("ore_clay") || path.equals("lush_caves_clay")
            || path.equals("fossil_lower") || path.equals("fossil_upper");
    }
}
