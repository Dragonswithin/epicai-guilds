package ai.epic.guilds.command;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.config.SettingsFiles;
import ai.epic.guilds.service.LeaderService.LeaderSpawnResult;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Checks actual admin messages against a customized pre-existing file for creation, replacement and failure. */
class AdminLeaderSpawnReportTest {
    @TempDir Path working;

    @Test
    void reportsRetiredIdsOnlyAfterSuccessAndPreservesAnExistingCustomSpawnMessage() throws Exception {
        Path file = working.resolve("messages.yml");
        String custom = "messages-version: 5\nleader-spawned: 'Custom %guild% #%id%'\n";
        Files.writeString(file, custom);
        var messages = new MessageService();
        messages.load(SettingsFiles.read(working).messages());
        List<String> sent = new ArrayList<>();
        CommandSender sender = (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class}, (proxy, method, args) -> {
                    if (method.getName().equals("sendMessage")) {
                        Object value = args[args.length - 1];
                        sent.add(value instanceof Component component
                                ? PlainTextComponentSerializer.plainText().serialize(component) : value.toString());
                    }
                    return null;
                });
        AdminLeaderCommandHandler.reportSpawn(messages, sender, "miner", new LeaderSpawnResult(true, 127, "ok", "",
                null, null));
        AdminLeaderCommandHandler.reportSpawn(messages, sender, "miner", new LeaderSpawnResult(true, 128, "ok", "",
                null, null, List.of(127L)));
        AdminLeaderCommandHandler.reportSpawn(messages, sender, "miner", new LeaderSpawnResult(false, 129,
                "cleanup_failed", "Core could not retire #128", null, null));
        assertThat(sent).containsExactly("Custom miner #127", "Custom miner #128",
                "Warning: replaced miner guildmaster #127 with #128.", "Core could not retire #128");
        assertThat(Files.readString(file)).isEqualTo(custom);
    }
}
