-- HELGuilds 449dce2 schema-v1 fixture, matching HelGuildsDatabaseImportTest.
-- Used only to generate isolated migration fixtures; never executed on a live database.
-- No player data or source from a live server is read.

CREATE TABLE schema_version (version INTEGER PRIMARY KEY);
INSERT INTO schema_version(version) VALUES (1);

CREATE TABLE players (
    player_uuid TEXT PRIMARY KEY, player_name TEXT NOT NULL, guild_id TEXT,
    guild_xp INTEGER NOT NULL DEFAULT 0, level INTEGER NOT NULL DEFAULT 1, joined_at TEXT,
    updated_at TEXT NOT NULL, last_switch_at TEXT, task_scoreboard_enabled INTEGER,
    guild_prefix_enabled INTEGER, passive_perks_enabled INTEGER);

CREATE TABLE assignments (
    id INTEGER PRIMARY KEY AUTOINCREMENT, player_uuid TEXT NOT NULL, guild_id TEXT NOT NULL,
    task_id TEXT NOT NULL, task_type TEXT NOT NULL, description TEXT NOT NULL,
    goal INTEGER NOT NULL, progress INTEGER NOT NULL DEFAULT 0, xp INTEGER NOT NULL,
    materials TEXT NOT NULL, entities TEXT NOT NULL, biomes TEXT NOT NULL DEFAULT '',
    enchantments TEXT NOT NULL DEFAULT '', potions TEXT NOT NULL DEFAULT '',
    issued_at TEXT NOT NULL, expires_at TEXT NOT NULL, turned_in INTEGER NOT NULL DEFAULT 0);

CREATE TABLE assignment_streaks (
    player_uuid TEXT NOT NULL, guild_id TEXT NOT NULL, streak_days INTEGER NOT NULL DEFAULT 0,
    last_completion_date TEXT, updated_at TEXT NOT NULL, PRIMARY KEY (player_uuid, guild_id));

CREATE TABLE kit_cooldowns (
    player_uuid TEXT NOT NULL, guild_id TEXT NOT NULL, kit_id TEXT NOT NULL,
    last_claimed_at TEXT NOT NULL, PRIMARY KEY (player_uuid, guild_id, kit_id));

CREATE TABLE boost_uses (
    player_uuid TEXT NOT NULL, guild_id TEXT NOT NULL, boost_key TEXT NOT NULL,
    use_date TEXT NOT NULL, uses INTEGER NOT NULL DEFAULT 0, updated_at TEXT NOT NULL,
    PRIMARY KEY (player_uuid, guild_id, boost_key, use_date));

CREATE TABLE passive_perk_preferences (
    player_uuid TEXT NOT NULL, guild_id TEXT NOT NULL, perk_key TEXT NOT NULL,
    enabled INTEGER NOT NULL, updated_at TEXT NOT NULL,
    PRIMARY KEY (player_uuid, guild_id, perk_key));

CREATE TABLE leaders (
    id INTEGER PRIMARY KEY AUTOINCREMENT, guild_id TEXT NOT NULL, world_name TEXT NOT NULL,
    world_key TEXT NOT NULL, x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL,
    yaw REAL NOT NULL, pitch REAL NOT NULL, entity_uuid TEXT, created_at TEXT NOT NULL);

CREATE TABLE switch_audit (
    id INTEGER PRIMARY KEY AUTOINCREMENT, player_uuid TEXT NOT NULL, from_guild TEXT,
    to_guild TEXT NOT NULL, switched_at TEXT NOT NULL);

CREATE TABLE guild_stock (
    guild_id TEXT NOT NULL, material TEXT NOT NULL, amount INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL, PRIMARY KEY (guild_id, material));

CREATE TABLE guild_potion_stock (
    guild_id TEXT NOT NULL, material TEXT NOT NULL, potion_type TEXT NOT NULL,
    amount INTEGER NOT NULL DEFAULT 0, updated_at TEXT NOT NULL,
    PRIMARY KEY (guild_id, material, potion_type));

CREATE TABLE guild_work_donations (
    guild_id TEXT NOT NULL, work_id TEXT NOT NULL, material TEXT NOT NULL,
    amount INTEGER NOT NULL DEFAULT 0, updated_at TEXT NOT NULL,
    PRIMARY KEY (guild_id, work_id, material));

CREATE TABLE guild_work_placements (
    guild_id TEXT NOT NULL, work_id TEXT NOT NULL, world_name TEXT NOT NULL,
    world_key TEXT NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL,
    rotation INTEGER NOT NULL DEFAULT 0, placed_by TEXT, placed_at TEXT NOT NULL,
    PRIMARY KEY (guild_id, work_id));
CREATE UNIQUE INDEX idx_leaders_guild_id ON leaders(guild_id);
