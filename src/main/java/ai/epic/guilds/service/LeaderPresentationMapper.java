package ai.epic.guilds.service;

import ai.epic.core.api.inventory.EquipmentSlot;
import ai.epic.core.api.inventory.ItemCosmetics;
import ai.epic.core.api.inventory.ItemKey;
import ai.epic.core.api.inventory.ItemStackSnapshot;
import ai.epic.core.api.inventory.Loadout;
import ai.epic.core.api.mannequin.MannequinPresentation;
import ai.epic.core.api.mannequin.MannequinSkin;
import ai.epic.core.api.mannequin.MannequinSkinModel;
import ai.epic.core.api.mannequin.MannequinSkinPatch;
import ai.epic.core.api.mannequin.MannequinSkinPlayer;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderCustomSkin;
import ai.epic.guilds.domain.LeaderEquipmentDefinition;
import ai.epic.guilds.domain.MannequinDefinition;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.ToIntFunction;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.profile.PlayerTextures;

/**
 * Translates a guild's configured leader ({@link MannequinDefinition}) into the presentation and
 * loadout EpicAI-Core applies to the leader's body.
 *
 * <p>The configured MiniMessage name becomes Core's formatted name with its plain text as the
 * display name. An absent secondary asks Core to clear the native mannequin description on spawn
 * and refresh. The skin source follows the
 * configuration's priority: a custom Mojang texture property, else a texture-asset patch
 * ({@code skin-texture} and {@code skin-model}), else the skin of the player named by
 * {@code profile-name}. Equipment becomes exact equipment slots holding one item each with its
 * plain and styled names, configured glint, leather dye and armour trim.
 *
 * <p>Uses Adventure only to strip MiniMessage to plain text and Bukkit's {@code Material} only to
 * read item keys and stack limits; it touches no live entity and holds no state.
 */
final class LeaderPresentationMapper {
    private static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");
    private static final int MAX_DISPLAY_NAME = 128;
    private static final int MAX_ITEM_NAME = 128;
    private static final Map<String, EquipmentSlot> SLOTS = Map.of(
            "main_hand", EquipmentSlot.MAIN_HAND,
            "off_hand", EquipmentSlot.OFF_HAND,
            "head", EquipmentSlot.HEAD,
            "chest", EquipmentSlot.CHEST,
            "legs", EquipmentSlot.LEGS,
            "feet", EquipmentSlot.FEET
    );

    private final MiniMessage miniMessage = MiniMessage.miniMessage();
    private final Logger logger;
    private final ToIntFunction<Material> stackLimit;

    LeaderPresentationMapper(Logger logger) {
        this(logger, Material::getMaxStackSize);
    }

    LeaderPresentationMapper(Logger logger, ToIntFunction<Material> stackLimit) {
        this.logger = logger;
        this.stackLimit = stackLimit;
    }

    MannequinPresentation presentation(GuildDefinition guild) {
        MannequinDefinition definition = guild.leader();
        String plainName = bounded(plain(definition.name()), MAX_DISPLAY_NAME);
        SkinSource skin = skinSource(definition);
        return new MannequinPresentation(
                plainName.isBlank() ? guild.id() : plainName,
                Optional.empty(),
                Optional.empty(),
                skin.skin(),
                true,
                Optional.of(definition.name()),
                skin.player(),
                skin.patch()
        );
    }

    Loadout loadout(GuildDefinition guild) {
        Map<EquipmentSlot, ItemStackSnapshot> equipment = new EnumMap<>(EquipmentSlot.class);
        for (Map.Entry<String, LeaderEquipmentDefinition> entry : guild.leader().equipment().entrySet()) {
            EquipmentSlot slot = SLOTS.get(entry.getKey());
            if (slot == null) {
                logger.warning("Unknown guild leader equipment slot for " + guild.id() + ": " + entry.getKey());
                continue;
            }
            equipment.put(slot, item(entry.getValue()));
        }
        return new Loadout(equipment, List.of());
    }

    /** The skin source and patch for a leader definition; at most one of skin and player is set. */
    static SkinSource skinSource(MannequinDefinition definition) {
        LeaderCustomSkin customSkin = definition.customSkin();
        if (customSkin != null) {
            return new SkinSource(
                    Optional.of(new MannequinSkin(
                            customSkin.textureValue(),
                            customSkin.signed() ? Optional.of(customSkin.textureSignature()) : Optional.empty())),
                    Optional.empty(),
                    Optional.empty());
        }
        if (definition.skinTexture() != null) {
            MannequinSkinModel model = definition.skinModel() == PlayerTextures.SkinModel.SLIM
                    ? MannequinSkinModel.SLIM
                    : MannequinSkinModel.WIDE;
            return new SkinSource(
                    Optional.empty(),
                    Optional.empty(),
                    Optional.of(new MannequinSkinPatch(
                            Optional.of(definition.skinTexture().asString()),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.of(model))));
        }
        if (PLAYER_NAME.matcher(definition.profileName()).matches()) {
            return new SkinSource(
                    Optional.empty(),
                    Optional.of(new MannequinSkinPlayer(Optional.of(definition.profileName()), Optional.empty())),
                    Optional.empty());
        }
        return new SkinSource(Optional.empty(), Optional.empty(), Optional.empty());
    }

    private ItemStackSnapshot item(LeaderEquipmentDefinition definition) {
        Optional<String> name = definition.name().isBlank()
                ? Optional.empty()
                : Optional.of(bounded(plain(definition.name()), MAX_ITEM_NAME)).filter(text -> !text.isBlank());
        return new ItemStackSnapshot(
                new ItemKey(definition.material().getKey().asString()),
                1,
                Math.max(1, stackLimit.applyAsInt(definition.material())),
                OptionalInt.empty(),
                OptionalInt.empty(),
                false,
                Map.of(),
                true,
                Optional.empty(),
                name,
                Map.of()
        ).withCosmetics(new ItemCosmetics(
                definition.name().isBlank() ? Optional.empty() : Optional.of(definition.name()),
                definition.glint() ? Optional.of(true) : Optional.empty(),
                definition.color() == null ? OptionalInt.empty() : OptionalInt.of(definition.color().asRGB()),
                Optional.ofNullable(definition.trim()).map(trim -> new ItemCosmetics.Trim(
                        "minecraft:" + trim.materialKey().toLowerCase(Locale.ROOT),
                        "minecraft:" + trim.patternKey().toLowerCase(Locale.ROOT)))
        ));
    }

    private String plain(String miniMessageText) {
        return PlainTextComponentSerializer.plainText().serialize(miniMessage.deserialize(miniMessageText)).strip();
    }

    private static String bounded(String text, int maximum) {
        return text.length() <= maximum ? text : text.substring(0, maximum);
    }

    record SkinSource(
            Optional<MannequinSkin> skin,
            Optional<MannequinSkinPlayer> player,
            Optional<MannequinSkinPatch> patch
    ) {
    }
}
