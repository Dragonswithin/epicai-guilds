#!/usr/bin/env python3
"""Generate bundled Guild Works Sponge v2 schematics.

The generated files are intentionally compact vanilla builds. They are starter
assets for EpicAI Guilds, not curated public build art.
The embedded "Source" tag keeps its original HELGuilds text so regenerated files
match the bundled ones byte for byte.
"""

from __future__ import annotations

import gzip
import hashlib
import random
import struct
from dataclasses import dataclass
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "src" / "main" / "resources" / "schematics"

TAG_END = 0
TAG_BYTE_ARRAY = 7
TAG_STRING = 8
TAG_LIST = 9
TAG_COMPOUND = 10
TAG_INT_ARRAY = 11

AIR = "minecraft:air"


@dataclass(frozen=True)
class Work:
    guild: str
    work_id: str
    name: str
    path: str
    template: str
    palette: tuple[str, ...]


WORKS: tuple[Work, ...] = (
    Work("miner", "smeltery", "Guild Smeltery", "miner/smeltery.schem", "workshop", ("stone_bricks", "deepslate_bricks", "blast_furnace", "iron_bars", "coal_block")),
    Work("miner", "ore_yard", "Ore Yard", "miner/ore_yard.schem", "yard", ("cobblestone", "rail", "raw_iron_block", "raw_copper_block", "stone_bricks")),
    Work("miner", "mine_office", "Mine Office", "miner/mine_office.schem", "house", ("deepslate_bricks", "oak_planks", "lantern", "glass", "chest")),
    Work("miner", "deepcore_depot", "Deepcore Depot", "miner/deepcore_depot.schem", "depot", ("polished_deepslate", "obsidian", "redstone_block", "deepslate_tiles", "iron_bars")),
    Work("farmer", "greenhouse", "Guild Greenhouse", "farmer/greenhouse.schem", "greenhouse", ("oak_planks", "glass", "dirt", "composter", "water")),
    Work("farmer", "granary", "Granary", "farmer/granary.schem", "barn", ("spruce_planks", "hay_block", "barrel", "oak_fence", "lantern")),
    Work("farmer", "irrigation_shed", "Irrigation Shed", "farmer/irrigation_shed.schem", "shed", ("cobblestone", "copper_block", "water", "composter", "oak_planks")),
    Work("farmer", "market_stall", "Market Stall", "farmer/market_stall.schem", "stall", ("oak_log", "white_wool", "hay_block", "barrel", "emerald_block")),
    Work("angler", "dock", "Guild Dock", "angler/dock.schem", "dock", ("oak_planks", "oak_fence", "barrel", "lantern", "water")),
    Work("angler", "bait_shack", "Bait Shack", "angler/bait_shack.schem", "shack", ("spruce_planks", "barrel", "cobweb", "kelp", "chest")),
    Work("angler", "fish_smoker", "Fish Smoker", "angler/fish_smoker.schem", "workshop", ("cobblestone", "smoker", "campfire", "dried_kelp_block", "spruce_planks")),
    Work("angler", "net_rack", "Net Rack", "angler/net_rack.schem", "rack", ("bamboo_block", "cobweb", "white_wool", "sea_lantern", "oak_planks")),
    Work("builder", "mason_yard", "Mason Yard", "builder/mason_yard.schem", "yard", ("stone_bricks", "stonecutter", "scaffolding", "lantern", "cobblestone")),
    Work("builder", "scaffold_tower", "Scaffold Tower", "builder/scaffold_tower.schem", "tower", ("scaffolding", "bamboo_block", "oak_planks", "iron_bars", "lantern")),
    Work("builder", "survey_hut", "Survey Hut", "builder/survey_hut.schem", "house", ("spruce_planks", "glass_pane", "copper_block", "lectern", "lantern")),
    Work("builder", "stoneworks", "Stoneworks", "builder/stoneworks.schem", "workshop", ("deepslate_bricks", "bricks", "terracotta", "quartz_block", "stonecutter")),
    Work("forester", "sawmill", "Guild Sawmill", "forester/sawmill.schem", "workshop", ("oak_log", "spruce_log", "stone_bricks", "iron_bars", "oak_planks")),
    Work("forester", "nursery", "Sapling Nursery", "forester/nursery.schem", "greenhouse", ("dirt", "moss_block", "oak_sapling", "birch_sapling", "glass")),
    Work("forester", "charcoal_kiln", "Charcoal Kiln", "forester/charcoal_kiln.schem", "kiln", ("cobblestone", "campfire", "charcoal_block", "iron_bars", "stone_bricks")),
    Work("forester", "lumber_yard", "Lumber Yard", "forester/lumber_yard.schem", "yard", ("stripped_oak_log", "stripped_spruce_log", "barrel", "iron_bars", "oak_planks")),
    Work("beastmaster", "stable", "Guild Stable", "beastmaster/stable.schem", "stable", ("oak_log", "hay_block", "oak_fence", "leather_block", "spruce_planks")),
    Work("beastmaster", "hatchery", "Hatchery", "beastmaster/hatchery.schem", "barn", ("oak_planks", "hay_block", "egg_block", "lantern", "oak_fence")),
    Work("beastmaster", "pasture_shelter", "Pasture Shelter", "beastmaster/pasture_shelter.schem", "stable", ("oak_fence", "oak_planks", "hay_block", "water", "grass_block")),
    Work("beastmaster", "trainer_pen", "Trainer Pen", "beastmaster/trainer_pen.schem", "arena", ("spruce_fence", "hay_block", "spruce_planks", "lantern", "dirt_path")),
    Work("engineer", "redstone_workshop", "Redstone Workshop", "engineer/redstone_workshop.schem", "workshop", ("stone_bricks", "redstone_block", "copper_block", "crafter", "redstone_lamp")),
    Work("engineer", "rail_depot", "Rail Depot", "engineer/rail_depot.schem", "depot", ("rail", "powered_rail", "iron_block", "redstone_block", "stone_bricks")),
    Work("engineer", "signal_tower", "Signal Tower", "engineer/signal_tower.schem", "tower", ("polished_deepslate", "redstone_lamp", "observer", "copper_block", "iron_bars")),
    Work("engineer", "machine_shed", "Machine Shed", "engineer/machine_shed.schem", "shed", ("piston", "hopper", "iron_block", "stone_bricks", "redstone_block")),
    Work("chef", "kitchen", "Guild Kitchen", "chef/kitchen.schem", "workshop", ("bricks", "smoker", "cauldron", "iron_block", "oak_planks")),
    Work("chef", "smokehouse", "Smokehouse", "chef/smokehouse.schem", "kiln", ("spruce_log", "campfire", "smoker", "charcoal_block", "cobblestone")),
    Work("chef", "pantry", "Pantry", "chef/pantry.schem", "house", ("barrel", "oak_planks", "hay_block", "carrots", "lantern")),
    Work("chef", "banquet_table", "Banquet Table", "chef/banquet_table.schem", "hall", ("oak_planks", "white_wool", "cake", "lantern", "barrel")),
    Work("librarian", "archive", "Guild Archive", "librarian/archive.schem", "library", ("bookshelf", "chiseled_bookshelf", "oak_planks", "lantern", "lectern")),
    Work("librarian", "scriptorium", "Scriptorium", "librarian/scriptorium.schem", "library", ("spruce_planks", "lectern", "bookshelf", "white_wool", "lantern")),
    Work("librarian", "map_room", "Map Room", "librarian/map_room.schem", "hall", ("oak_planks", "oak_trapdoor", "glowstone", "cartography_table", "lantern")),
    Work("librarian", "enchanting_study", "Enchanting Study", "librarian/enchanting_study.schem", "tower", ("bookshelf", "enchanting_table", "lapis_block", "amethyst_block", "deepslate_bricks")),
    Work("alchemist", "brewing_lab", "Brewing Lab", "alchemist/brewing_lab.schem", "lab", ("cobblestone", "brewing_stand", "glass", "nether_wart_block", "cauldron")),
    Work("alchemist", "reagent_vault", "Reagent Vault", "alchemist/reagent_vault.schem", "depot", ("stone_bricks", "iron_block", "glowstone", "redstone_block", "chest")),
    Work("alchemist", "netherwart_house", "Netherwart House", "alchemist/netherwart_house.schem", "greenhouse", ("soul_sand", "nether_wart", "crimson_planks", "shroomlight", "glass")),
    Work("alchemist", "cauldron_yard", "Cauldron Yard", "alchemist/cauldron_yard.schem", "yard", ("cobblestone", "cauldron", "copper_block", "water", "stone_bricks")),
    Work("adventurer", "expedition_camp", "Expedition Camp", "adventurer/expedition_camp.schem", "camp", ("campfire", "oak_log", "white_wool", "chest", "coarse_dirt")),
    Work("adventurer", "trophy_post", "Trophy Post", "adventurer/trophy_post.schem", "monument", ("bone_block", "deepslate_bricks", "blaze_rod_block", "ender_pearl_block", "lantern")),
    Work("adventurer", "trailhead", "Trailhead", "adventurer/trailhead.schem", "trail", ("gravel", "stone_bricks", "compass_block", "lantern", "oak_planks")),
    Work("adventurer", "supply_tent", "Supply Tent", "adventurer/supply_tent.schem", "camp", ("white_wool", "leather_block", "barrel", "oak_planks", "campfire")),
)

ALIASES = {
    "charcoal_block": "minecraft:coal_block",
    "leather_block": "minecraft:brown_wool",
    "egg_block": "minecraft:white_wool",
    "carrots": "minecraft:carrots",
    "blaze_rod_block": "minecraft:yellow_wool",
    "ender_pearl_block": "minecraft:green_wool",
    "compass_block": "minecraft:lodestone",
}


def block(name: str) -> str:
    if name in ALIASES:
        return ALIASES[name]
    if name.startswith("minecraft:"):
        return name
    return f"minecraft:{name}"


class Build:
    def __init__(self, width: int, height: int, length: int):
        self.width = width
        self.height = height
        self.length = length
        self.blocks: dict[tuple[int, int, int], str] = {}

    def set(self, x: int, y: int, z: int, b: str) -> None:
        if 0 <= x < self.width and 0 <= y < self.height and 0 <= z < self.length:
            self.blocks[(x, y, z)] = block(b)

    def fill(self, x1: int, y1: int, z1: int, x2: int, y2: int, z2: int, b: str) -> None:
        for x in range(min(x1, x2), max(x1, x2) + 1):
            for y in range(min(y1, y2), max(y1, y2) + 1):
                for z in range(min(z1, z2), max(z1, z2) + 1):
                    self.set(x, y, z, b)

    def perimeter(self, y: int, b: str, inset: int = 1) -> None:
        self.fill(inset, y, inset, self.width - inset - 1, y, inset, b)
        self.fill(inset, y, self.length - inset - 1, self.width - inset - 1, y, self.length - inset - 1, b)
        self.fill(inset, y, inset, inset, y, self.length - inset - 1, b)
        self.fill(self.width - inset - 1, y, inset, self.width - inset - 1, y, self.length - inset - 1, b)


def seed_for(work: Work) -> int:
    return int(hashlib.sha256(f"{work.guild}:{work.work_id}".encode()).hexdigest()[:8], 16)


def add_roof(build: Build, y: int, roof: str, inset: int = 0) -> None:
    build.fill(inset, y, inset, build.width - inset - 1, y, build.length - inset - 1, roof)
    if y + 1 < build.height:
        build.fill(inset + 1, y + 1, inset + 1, build.width - inset - 2, y + 1, build.length - inset - 2, roof)


def add_basic_room(build: Build, p: tuple[str, ...], wall_height: int = 4) -> None:
    floor, wall, accent, window, roof = (block(x) for x in p)
    build.fill(1, 0, 1, build.width - 2, 0, build.length - 2, floor)
    for y in range(1, wall_height + 1):
        build.perimeter(y, wall)
    for x in range(3, build.width - 3, 4):
        build.set(x, 2, 1, window)
        build.set(x, 2, build.length - 2, window)
    for z in range(3, build.length - 3, 4):
        build.set(1, 2, z, window)
        build.set(build.width - 2, 2, z, window)
    build.set(build.width // 2, 1, 1, AIR)
    build.set(build.width // 2, 2, 1, AIR)
    build.fill(1, wall_height + 1, 1, build.width - 2, wall_height + 1, build.length - 2, roof)
    build.set(2, 1, 2, accent)
    build.set(build.width - 3, 1, build.length - 3, accent)


def build_schematic(work: Work) -> Build:
    rnd = random.Random(seed_for(work))
    p = tuple(block(x) for x in work.palette)
    template = work.template
    build = Build(13, 9, 13)

    if template in {"house", "shack", "shed", "workshop", "lab", "library"}:
        add_basic_room(build, p, wall_height=4)
        if template == "workshop":
            build.fill(4, 1, 4, 8, 1, 8, p[2])
        if template == "lab":
            build.fill(3, 1, 4, 9, 1, 8, p[1])
            build.fill(5, 2, 5, 7, 2, 7, p[4])
        if template == "library":
            build.fill(2, 1, 2, 2, 3, 10, p[0])
            build.fill(10, 1, 2, 10, 3, 10, p[1])
            build.set(6, 1, 6, p[3])
    elif template == "greenhouse":
        build.fill(1, 0, 1, 11, 0, 11, p[0])
        build.fill(2, 1, 2, 10, 1, 10, p[2])
        for y in range(1, 5):
            build.perimeter(y, p[1])
        add_roof(build, 5, p[1], inset=1)
        for x in (3, 6, 9):
            build.fill(x, 1, 3, x, 1, 9, p[4] if x == 6 else p[2])
        build.set(6, 1, 1, AIR)
        build.set(6, 2, 1, AIR)
    elif template in {"yard", "arena"}:
        build.fill(1, 0, 1, 11, 0, 11, p[0])
        for i in range(1, 12):
            build.set(i, 1, 1, p[1])
            build.set(i, 1, 11, p[1])
            build.set(1, 1, i, p[1])
            build.set(11, 1, i, p[1])
        build.fill(4, 1, 4, 5, 2, 5, p[2])
        build.fill(8, 1, 7, 9, 2, 8, p[3])
        build.set(6, 1, 1, AIR)
    elif template == "dock":
        build.fill(1, 0, 1, 11, 0, 5, p[0])
        build.fill(5, 0, 5, 7, 0, 11, p[0])
        for x, z in ((1, 1), (11, 1), (1, 5), (11, 5), (5, 11), (7, 11)):
            build.fill(x, 1, z, x, 3, z, p[1])
        build.set(3, 1, 3, p[2])
        build.set(9, 1, 3, p[3])
        build.fill(1, 0, 6, 11, 0, 11, p[4])
    elif template == "rack":
        build.fill(1, 0, 1, 11, 0, 11, p[4])
        for x in (3, 6, 9):
            build.fill(x, 1, 3, x, 5, 3, p[0])
            build.fill(x, 1, 9, x, 5, 9, p[0])
            build.fill(x, 4, 4, x, 4, 8, p[1])
        build.set(6, 1, 6, p[3])
    elif template == "tower":
        build.fill(3, 0, 3, 9, 0, 9, p[0])
        for y in range(1, 7):
            build.fill(3, y, 3, 9, y, 3, p[0])
            build.fill(3, y, 9, 9, y, 9, p[0])
            build.fill(3, y, 3, 3, y, 9, p[0])
            build.fill(9, y, 3, 9, y, 9, p[0])
        add_roof(build, 7, p[1], inset=2)
        build.set(6, 1, 3, AIR)
        build.set(6, 2, 3, AIR)
        build.set(6, 5, 6, p[2])
    elif template in {"barn", "stable"}:
        build.fill(1, 0, 1, 11, 0, 11, p[4])
        for y in range(1, 5):
            build.perimeter(y, p[0])
        build.fill(2, 1, 2, 5, 1, 5, p[1])
        build.fill(7, 1, 2, 10, 1, 5, p[2])
        build.fill(2, 1, 7, 10, 1, 10, p[2])
        add_roof(build, 5, p[0], inset=1)
        build.set(6, 1, 1, AIR)
        build.set(6, 2, 1, AIR)
    elif template == "depot":
        add_basic_room(build, p, wall_height=3)
        build.fill(3, 1, 3, 9, 2, 4, p[2])
        build.fill(3, 1, 8, 9, 2, 9, p[3])
        build.fill(1, 4, 1, 11, 4, 11, p[4])
    elif template == "kiln":
        build.fill(2, 0, 2, 10, 0, 10, p[0])
        build.fill(4, 1, 4, 8, 4, 8, p[0])
        build.fill(5, 1, 5, 7, 1, 7, p[1])
        build.fill(5, 5, 5, 7, 6, 7, p[3])
        build.fill(2, 1, 2, 3, 2, 10, p[4])
    elif template == "stall":
        build.fill(2, 0, 2, 10, 0, 10, p[0])
        for x, z in ((2, 2), (10, 2), (2, 10), (10, 10)):
            build.fill(x, 1, z, x, 4, z, p[0])
        add_roof(build, 5, p[1], inset=1)
        build.fill(4, 1, 5, 8, 1, 6, p[2])
        build.set(6, 1, 8, p[4])
    elif template == "hall":
        add_basic_room(build, p, wall_height=4)
        build.fill(3, 1, 6, 9, 1, 6, p[1])
        build.set(2, 1, 2, p[2])
        build.set(10, 1, 10, p[3])
    elif template == "camp":
        build.fill(1, 0, 1, 11, 0, 11, p[4])
        build.fill(3, 1, 3, 9, 1, 9, p[0])
        for x, z in ((3, 3), (9, 3), (3, 9), (9, 9)):
            build.fill(x, 1, z, x, 3, z, p[1])
        build.fill(4, 4, 4, 8, 4, 8, p[2])
        build.set(6, 1, 6, p[3])
    elif template == "monument":
        build.fill(2, 0, 2, 10, 0, 10, p[1])
        build.fill(5, 1, 5, 7, 5, 7, p[0])
        build.set(6, 6, 6, p[2])
        build.set(4, 2, 6, p[3])
        build.set(8, 2, 6, p[3])
    elif template == "trail":
        build.fill(1, 0, 1, 11, 0, 11, "grass_block")
        build.fill(5, 0, 1, 7, 0, 11, p[0])
        build.fill(2, 1, 2, 4, 3, 4, p[1])
        build.set(6, 1, 6, p[2])
        build.set(6, 2, 6, p[3])

    for _ in range(10):
        x = rnd.randrange(2, 11)
        z = rnd.randrange(2, 11)
        if (x, 1, z) not in build.blocks:
            build.set(x, 1, z, p[rnd.randrange(len(p))])
    return build


def write_name(buf: bytearray, name: str) -> None:
    encoded = name.encode("utf-8")
    buf.extend(struct.pack(">H", len(encoded)))
    buf.extend(encoded)


def tag_header(buf: bytearray, tag: int, name: str) -> None:
    buf.append(tag)
    write_name(buf, name)


def tag_int(buf: bytearray, name: str, value: int) -> None:
    tag_header(buf, 3, name)
    buf.extend(struct.pack(">i", value))


def tag_short(buf: bytearray, name: str, value: int) -> None:
    tag_header(buf, 2, name)
    buf.extend(struct.pack(">h", value))


def tag_string(buf: bytearray, name: str, value: str) -> None:
    tag_header(buf, TAG_STRING, name)
    write_name(buf, value)


def tag_int_array(buf: bytearray, name: str, values: list[int]) -> None:
    tag_header(buf, TAG_INT_ARRAY, name)
    buf.extend(struct.pack(">i", len(values)))
    for value in values:
        buf.extend(struct.pack(">i", value))


def tag_byte_array(buf: bytearray, name: str, values: bytes) -> None:
    tag_header(buf, TAG_BYTE_ARRAY, name)
    buf.extend(struct.pack(">i", len(values)))
    buf.extend(values)


def empty_list(buf: bytearray, name: str, child_tag: int = TAG_COMPOUND) -> None:
    tag_header(buf, TAG_LIST, name)
    buf.append(child_tag)
    buf.extend(struct.pack(">i", 0))


def start_compound(buf: bytearray, name: str) -> None:
    tag_header(buf, TAG_COMPOUND, name)


def end_compound(buf: bytearray) -> None:
    buf.append(TAG_END)


def encode_varint(value: int) -> bytes:
    out = bytearray()
    while True:
        temp = value & 0x7F
        value >>= 7
        if value:
            temp |= 0x80
        out.append(temp)
        if not value:
            return bytes(out)


def write_schematic(build: Build, name: str, out_path: Path) -> None:
    palette: dict[str, int] = {AIR: 0}
    for b in build.blocks.values():
        palette.setdefault(b, len(palette))
    block_data = bytearray()
    for y in range(build.height):
        for z in range(build.length):
            for x in range(build.width):
                block_data.extend(encode_varint(palette[build.blocks.get((x, y, z), AIR)]))

    buf = bytearray()
    start_compound(buf, "Schematic")
    tag_int(buf, "Version", 2)
    tag_int(buf, "DataVersion", 3953)
    tag_short(buf, "Width", build.width)
    tag_short(buf, "Height", build.height)
    tag_short(buf, "Length", build.length)
    tag_int_array(buf, "Offset", [0, 0, 0])
    tag_int(buf, "PaletteMax", len(palette))
    start_compound(buf, "Palette")
    for state, idx in palette.items():
        tag_int(buf, state, idx)
    end_compound(buf)
    tag_byte_array(buf, "BlockData", bytes(block_data))
    empty_list(buf, "BlockEntities")
    empty_list(buf, "Entities")
    start_compound(buf, "Metadata")
    tag_string(buf, "Name", name)
    tag_string(buf, "Source", "HELGuilds generated bundled schematic")
    end_compound(buf)
    end_compound(buf)

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with gzip.open(out_path, "wb") as handle:
        handle.write(buf)


def main() -> None:
    for work in WORKS:
        write_schematic(build_schematic(work), work.name, OUT / work.path)
    print(f"generated {len(WORKS)} schematics under {OUT.relative_to(ROOT)}")


if __name__ == "__main__":
    main()
