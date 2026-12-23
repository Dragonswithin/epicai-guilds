package ai.epic.guilds.config;

import java.util.Objects;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.ParsingException;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Renders the messages of {@code messages.yml}. A message that the server's file does not have comes
 * from the bundled one, which {@link SettingsFiles} puts behind it, and the file is not rewritten.
 */
public final class MessageService {
    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private YamlConfiguration messages;
    private Component prefix = Component.empty();

    /**
     * Takes other messages from here on.
     *
     * @param messages what {@link SettingsFiles} read
     * @throws ConfigLoadException when the prefix is not valid MiniMessage; the messages stay as they were
     */
    public void load(YamlConfiguration messages) {
        try {
            prefix = miniMessage.deserialize(messages.getString("prefix", ""));
        } catch (ParsingException ex) {
            throw new ConfigLoadException("messages.yml has a prefix that is not valid MiniMessage: " + ex.getMessage(), ex);
        }
        this.messages = messages;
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
