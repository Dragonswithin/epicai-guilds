package ai.epic.guilds.config;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;

/** Renders administrator-customized messages, falling back to bundled additions without rewriting the installed file. */
public final class MessageService {
    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private YamlConfiguration messages;
    private Component prefix = Component.empty();

    public void load(File file) {
        messages = YamlConfiguration.loadConfiguration(file);
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                MessageService.class.getResourceAsStream("/messages.yml")), StandardCharsets.UTF_8)) {
            messages.setDefaults(YamlConfiguration.loadConfiguration(reader));
        } catch (IOException ex) {
            throw new IllegalStateException("Could not read bundled Guilds messages", ex);
        }
        prefix = miniMessage.deserialize(messages.getString("prefix", ""));
    }

    public void send(CommandSender sender, String key) {
        send(sender, key, Map.of());
    }

    public void send(CommandSender sender, String key, Map<String, String> placeholders) {
        sender.sendMessage(render(key, placeholders));
    }

    public Component render(String key, Map<String, String> placeholders) {
        String raw = Objects.requireNonNullElse(messages.getString(key), "<red>Missing message: " + key + "</red>");
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            raw = raw.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return prefix.append(miniMessage.deserialize(raw));
    }
}
