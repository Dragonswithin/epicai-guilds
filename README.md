# EpicAI Guilds

EpicAI Guilds adds profession guilds to Paper 26.3. Players can join a guild,
complete assignments, trade in shops and earn kits, boosts and passive perks.
[EpicAI-Core](https://github.com/Dragonswithin/epicai_core) controls guildmaster
bodies and provides the economy API. Guilds stores progress in SQLite.

## Build and test

Use JDK 25, Bash and Python 3.11 or newer. Clone both projects side by side:

```bash
git clone https://github.com/Dragonswithin/epicai_core.git
git clone https://github.com/Dragonswithin/epicai-guilds.git
cd epicai-guilds
scripts/run_gradle_serial.sh build
```

The script builds Core's API jar and reads its Paper version. Set
`EPIC_AI_CORE_ROOT` for a different Core checkout. To supply an existing
API jar, set `EPIC_AI_CORE_API_JAR` to its absolute path as well.
The build runs offline plugin tests, checks Core API usage and verifies
that the separate acceptance harness stays out of the plugin jar.

## Install

Build the Core runtime with `./gradlew jar` in the Core checkout. Install
that runtime and `build/libs/epicai-guilds-0.1.0-SNAPSHOT.jar` in the Paper
server's `plugins/` directory and restart. Guilds requires Core API 3.25
or a later 3.x minor with the required guildmaster capabilities.

Use the unclassified Guilds jar: the `-plain` jar lacks database dependencies.
The `acceptance/` module is for isolated restart and recovery testing only.
See [configuration](src/main/resources/config.yml) and
[commands and permissions](src/main/resources/plugin.yml) for customization.

## License

EpicAI Guilds is licensed under the [GNU General Public License version 3 only](LICENSE)
(`GPL-3.0-only`). Bundled dependencies retain their own licenses.
