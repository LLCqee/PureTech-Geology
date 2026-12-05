from pathlib import Path
import json
import re
import struct
import sys

ROOT = Path(__file__).resolve().parents[1] / "src/main/resources"
ASSET = ROOT / "assets/tech_geology"
DATA = ROOT / "data/tech_geology"
PLANNED_BLOCKS = set((
    "shale gneiss gabbro siltstone conglomerate peat "
    "hematite magnetite chalcopyrite sphalerite galena bituminous_coal "
    "redstone_sandstone uraninite pentlandite peridotite slate marble "
    "quartzite goethite pyrite malachite smithsonite native_gold "
    "cassiterite scheelite chromite gibbsite spodumene gypsum "
    "halite fluorite graphite lignite mineralized_gravel mineralized_rock "
    "lapis_marble"
).split())
BLOCKS = PLANNED_BLOCKS | {"strata_sandstone", "vein_quartz"}
RAW = set((
    "hematite magnetite chalcopyrite sphalerite galena uraninite "
    "pentlandite goethite pyrite malachite smithsonite native_gold "
    "cassiterite scheelite chromite gibbsite spodumene gypsum "
    "halite fluorite graphite molybdenite ilmenite monazite "
    "xenotime zircon apatite"
).split())
ASSAYS = {
    "mineralized_gravel": ("ilmenite", "zircon", "xenotime"),
    "mineralized_rock": ("molybdenite", "monazite", "apatite"),
}
JAVA = ROOT.parent / "java/tech/geology/content/GeologyContent.java"


def unique(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError(f"duplicate JSON key {key}")
        result[key] = value
    return result


def read(path):
    return json.loads(path.read_text(encoding="utf8"), object_pairs_hook=unique)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def check_local_texture(texture):
    if not texture.startswith("tech_geology:"):
        return
    image = (ASSET / "textures" / (texture.split(":", 1)[1] + ".png")).read_bytes()
    require(image.startswith(b"\x89PNG\r\n\x1a\n") and struct.unpack(">II", image[16:24]) == (16, 16),
            f"{texture} must be a 16x16 PNG")


def check():
    dims = read(DATA / "worldgen/world_preset/geology.json")["dimensions"]
    over = dims["minecraft:overworld"]["generator"]
    require(over["type"] == "tech_geology:geology" and over["settings"] == "tech_geology:overworld", "wrong Overworld generator")
    require(over["geology_version"] == 8, "new geology preset must use the current petroleum generation rules")
    require(dims["minecraft:the_nether"]["generator"]["settings"] == "minecraft:nether", "wrong Nether generator")
    require(dims["minecraft:the_end"]["generator"]["settings"] == "minecraft:end", "wrong End generator")
    require("tech_geology:geology" in read(ROOT / "data/minecraft/tags/worldgen/world_preset/normal.json")["values"], "missing selectable preset")
    settings = read(DATA / "worldgen/noise_settings/overworld.json")
    density = json.dumps(settings["noise_router"]["final_density"])
    require("sloped_cheese" in density and "caves/" not in density and "noodle" not in density, "invalid terrain-only density")
    require(settings["ore_veins_enabled"] is False, "vanilla large veins enabled")
    found = {file.stem for file in (ASSET / "blockstates").glob("*.json")}
    require(BLOCKS <= found, f"missing blockstates: {sorted(BLOCKS-found)}")
    java = JAVA.read_text(encoding="utf8")
    registered = set(re.findall(r'(?:naturalBlock|carrierBlock)\("([a-z_]+)"', java))
    require(registered == BLOCKS, f"block registry coverage: {sorted(registered ^ BLOCKS)}")
    raw_registered = set(re.findall(r'ITEMS\.registerSimpleItem\("raw_([a-z_]+)"', java))
    require(raw_registered == RAW, f"mineral registry coverage: {sorted(raw_registered ^ RAW)}")
    for key in sorted(found):
        state = read(ASSET / "blockstates" / (key + ".json"))["variants"][""]
        model_id = state["model"]
        require(model_id.startswith("tech_geology:block/"), f"{key}: unknown block model {model_id}")
        model = read(ASSET / "models" / (model_id.split(":", 1)[1] + ".json"))
        for texture in model["textures"].values():
            check_local_texture(texture)
        parent = read(ASSET / "models/item" / (key + ".json"))["parent"]
        require(parent == model_id, f"{key}: wrong item model parent")
        loot = read(DATA / "loot_table/blocks" / (key + ".json"))
        require(loot["type"] == "minecraft:block" and loot["pools"], f"{key}: missing block loot")
        if key in ASSAYS:
            entries = loot["pools"][0]["entries"][0]["children"]
            require(entries[0]["functions"][0]["properties"] == ["assay"], f"{key}: Silk Touch loses sample identity")
            expected = [(f"tech_geology:raw_{ore}", {"assay": str(n)}) for n, ore in enumerate(ASSAYS[key])]
            actual = [(entry["name"], entry["conditions"][0]["properties"]) for entry in entries[1:]]
            require(actual == expected, f"{key}: mineral assay loot mapping differs")
        elif key in RAW:
            entries = loot["pools"][0]["entries"][0]["children"]
            require(entries[-1]["name"] == f"tech_geology:raw_{key}", f"{key}: missing normal mineral drop")
    check_local_texture(read(ASSET / "models/item/chunk_slicer.json")["textures"]["layer0"])
    for key in RAW:
        model = read(ASSET / "models/item" / ("raw_" + key + ".json"))
        require(model["textures"]["layer0"] == f"tech_geology:item/raw_{key}", f"{key}: no distinct mineral item texture")
        check_local_texture(model["textures"]["layer0"])
    for lang in ("en_us", "zh_cn"):
        translations = read(ASSET / "lang" / (lang + ".json"))
        require(translations.get("item.tech_geology.chunk_slicer"), f"{lang}: missing slicer name")
        require(translations.get("itemGroup.tech_geology.geology"), f"{lang}: missing creative tab name")
        for key in found:
            require(translations.get("block.tech_geology." + key), f"{lang}: missing {key}")
        for key in RAW:
            require(translations.get("item.tech_geology.raw_" + key), f"{lang}: missing raw_{key}")
        for key, ores in ASSAYS.items():
            for index in range(len(ores)):
                require(translations.get(f"block.tech_geology.{key}.assay.{index}"),
                        f"{lang}: missing sample label {key}.{index}")


if __name__ == "__main__":
    try:
        check()
    except (KeyError, ValueError, OSError) as error:
        sys.exit(f"Geology resource check failed: {error}")
    print(f"Geology rules 8, {len(PLANNED_BLOCKS)} planned blocks + strata sandstone and vein quartz, "
          f"{len(RAW)} mineral items and {sum(map(len, ASSAYS.values()))} carrier samples passed.")
