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

### Update

**The plugin replaces an older `config.yml` with its new default.** This version
has `config-version: 34`, and the one before had 33. Your file stays beside the
new one as `config.yml.v33.<time>.bak`, but its settings no longer apply. To keep
them, stop the server and change your `config.yml` before you start the new
version:

1. Set `config-version: 34`.
2. Put these lines at the end of the file. No other setting is new.

```yaml
ai-tools:
  access: "off"
```

If the new version has run already, stop the server, put the `.bak` file back as
`config.yml` and make the same two changes.

## AI tools

While the server runs, an AI assistant on the same computer can ask the plugin
about its guilds, their leaders and their members, and why a player gets no new
Assignments. If you allow it, the assistant can also place and remove guild
leaders, change a player's Guild XP and Assignments, empty the Guild Shops and
reload the configuration.

**The tools are off until you switch them on.** Set `ai-tools.access` in
`plugins/EpicAI-Guilds/config.yml` and restart the server; a reload does not
apply it. A `config.yml` from an earlier version lacks this setting, and
[Update](#update) has the lines to add.

| `ai-tools.access` | What an assistant may do |
| --- | --- |
| `"off"` | Nothing. This is the default, also when the word is missing or unknown. |
| `"read"` | Use the reads below. |
| `"full"` | Use the reads and the changes below. |

**What an assistant learns about your players.** Answers hold player names and
UUIDs and say who is connected. They cover everyone who joined the server while
the plugin ran, also while offline: guild, rank, Guild XP, Assignments and
streak, when the player joined the guild and when each Kit was last claimed. With
`full`, the plan of `place_leader` also says where the named player stands.
Nobody in the game is told that an assistant asked. An assistant whose model runs
on somebody else's computers, as Claude's does, sends the answers to the company
that runs it, so switch the tools on only if that is all right for you and your
players.

### Reads

| Read | What it answers |
| --- | --- |
| `status` | The plugin version, whether EpicAI-Core and the guild storage work, the optional integrations, how many guilds, members and leaders there are, and which connected players' guild actions are paused. |
| `guilds` | Every guild with its ID, name, number of members, how many kinds of items its Guild Shop has in stock, and whether it has a leader, with a note when something is wrong with that leader. |
| `guild` | One guild: the join cost, what each Guild Level unlocks, where its leader was placed, and its members. |
| `member` | One player: guild, rank, progress to the next Guild Level, the current Assignment set with what is finished, the streak, and when each Kit was last claimed. |
| `explain_assignment` | Why a player can or cannot get new Assignments now: each rule, the value it saw and what would satisfy it. |

No read changes anything, sends a message, gives out an Assignment or touches a
leader. Guilds keeps only a player's current Assignment set, so no read can tell
what was finished before it.

### Changes

| Change | What it does | How to undo it |
| --- | --- | --- |
| `reload_config` | Loads `config.yml` and `messages.yml` again for everyone at once, like `/epicaiguilds reload`. Edit the files first. | Put the old values back into the files and load them again. A plan names up to 100 changed values; with more, it counts as permanent, because it does not name every old one. |
| `place_leader` | Places a guild's leader where a connected player stands, and removes the one before. | Place it again from the spot that the plan names. It then has a new ID, and what an operator set on the old one in EpicAI-Core has to be set again. |
| `remove_leader` | Removes a guild's leader. Until there is a new one, players cannot join or leave that guild, use its Guild Shop or turn Assignments in. | Place a new one at the spot that the plan names. The same goes for its ID and settings. |
| `set_guild_xp` | Sets a connected player's Guild XP, and the Guild Level that follows from it. | Set the old value. What the player did meanwhile stays done, such as claiming a Kit. |
| `reset_progress` | Starts a connected player's guild progress again: 0 Guild XP, Guild Level I, and no Assignments, streak or Kit cooldowns. The player stays in the guild. | Only the Guild XP can be set again. **The rest is lost for good.** |
| `reroll_assignment` | Gives a connected player a new Assignment set at once. The plugin draws it, and nobody can choose. | **Not at all:** the old set is deleted with its progress. If the player had none, `clear_assignment` deletes the new one. |
| `clear_assignment` | Deletes a connected player's Assignment set. The plan says when the next one comes. | **Not at all.** |
| `clear_shops` | Deletes everything that the Guild Shops of all guilds have in stock, like `/epicaiguilds shop clear`. It cannot be limited to one guild. | **Not at all.** |

Calling a change changes nothing yet. The assistant gets a plan that says what
will be different, what that replaces and how to undo it, and applying the plan
is a second step. It is refused when something that the plan shows has changed
since. The plugin cannot see whether you agreed, so have your assistant's program
ask you before each `plugin_apply`. Each change is a line in the server log, with
the state before and after. Some end a moment after the answer; the log then says
how, and the reads show the result.

**What nothing can undo takes a second agreement.** Such a plan says `permanent`,
and applying it does nothing until the assistant confirms that too, which it may
do only when you agreed to exactly that.

An operator can do all of this in the game with `/epicaiguilds`, by the same
rules. Adding to a player's Guild XP and importing the data of the old HELGuilds
plugin stay commands. The tools describe these commands but cannot run them.

### Connect an assistant

The plugin's jar is also the program that an assistant starts to reach the
running plugin: an MCP
([Model Context Protocol](https://modelcontextprotocol.io)) server on standard
input and output. It opens no port. With Claude Code, for example:

```bash
claude mcp add epicai-guilds -- java -jar /path/to/server/plugins/epicai-guilds-0.1.0-SNAPSHOT.jar mcp
```

Other assistants take the same command in their MCP settings. It needs Linux or
macOS, the Java version that runs the server, and the system account that runs
the server. The assistant gets three tools: `plugin_tools` lists the operations,
`plugin_call` reads or plans a change, and `plugin_apply` makes a planned change.
So you can allow the first two for good and be asked each time for the third. To
test the connection, run the `java` command with `check` in place of `mcp`.

Allowing `plugin_call` for good also lets the assistant read all that the answers
hold about your players without asking you.

The file name holds the version, so the command changes with an update unless you
rename the file. The running plugin decides what is allowed, and no tool can
change `ai-tools.access`. The program reaches it through `ai-tools.sock`, a
private file in the plugin's folder that is there while the server runs with the
tools on. It looks for that folder beside the jar; if you keep the jar elsewhere,
add `--folder` and the path of `plugins/EpicAI-Guilds` to the command. Where the
file cannot be opened, for example on Windows, the plugin logs a warning and works
as usual without the tools.

In the code, `GuildTools` holds the reads, and `GuildToolChanges` and
`MemberToolChanges` hold the changes. The `Tool...` classes beside them know
nothing about guilds; other plugins by the same authors hold the same files.

## License

EpicAI Guilds is licensed under the [GNU General Public License version 3 only](LICENSE)
(`GPL-3.0-only`). Bundled dependencies retain their own licenses.
