Guild Works Schematics
======================

These bundled Sponge v2 `.schem` files are generated EpicAI Guilds starter assets,
not downloaded third-party builds. Regenerate them with:

```sh
python3 scripts/generate_guild_work_schematics.py
```

The plugin copies missing configured schematics from the jar into the plugin
data folder on startup/reload. Existing server-local schematic files are left
untouched so admins can replace individual builds later without losing edits.
