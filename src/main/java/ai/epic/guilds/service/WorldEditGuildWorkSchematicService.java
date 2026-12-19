package ai.epic.guilds.service;

import ai.epic.guilds.domain.GuildWorkDefinition;
import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.extent.clipboard.Clipboard;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormat;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardFormats;
import com.sk89q.worldedit.extent.clipboard.io.ClipboardReader;
import com.sk89q.worldedit.function.operation.Operation;
import com.sk89q.worldedit.function.operation.Operations;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.math.transform.AffineTransform;
import com.sk89q.worldedit.session.ClipboardHolder;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.plugin.java.JavaPlugin;

public final class WorldEditGuildWorkSchematicService implements GuildWorkSchematicService {
    private final JavaPlugin plugin;
    private final Map<String, GuildWorkSchematicPreview> previewCache = new HashMap<>();

    public WorldEditGuildWorkSchematicService(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean available() {
        return true;
    }

    @Override
    public GuildWorkSchematicPreview preview(GuildWorkDefinition work) {
        return previewCache.computeIfAbsent(work.schematicPath() + "|" + work.maxBlocks(), ignored -> loadPreview(work));
    }

    @Override
    public void paste(GuildWorkDefinition work, Location origin, int rotation) {
        if (origin.getWorld() == null) {
            throw new GuildWorkSchematicException("Guild Works placement world is missing.");
        }
        Clipboard clipboard = loadClipboard(work);
        try (EditSession editSession = WorldEdit.getInstance().newEditSession(BukkitAdapter.adapt(origin.getWorld()))) {
            ClipboardHolder holder = new ClipboardHolder(clipboard);
            holder.setTransform(new AffineTransform().rotateY(Math.floorMod(rotation, 360)));
            Operation operation = holder.createPaste(editSession)
                    .to(BlockVector3.at(origin.getBlockX(), origin.getBlockY(), origin.getBlockZ()))
                    .ignoreAirBlocks(true)
                    .copyEntities(false)
                    .build();
            Operations.complete(operation);
        } catch (Exception ex) {
            throw new GuildWorkSchematicException("Could not paste Guild Works schematic " + work.schematicPath(), ex);
        }
    }

    private GuildWorkSchematicPreview loadPreview(GuildWorkDefinition work) {
        Clipboard clipboard = loadClipboard(work);
        BlockVector3 origin = clipboard.getOrigin();
        ArrayList<GuildWorkBlockOffset> blocks = new ArrayList<>();
        int blockCount = 0;
        for (BlockVector3 point : clipboard.getRegion()) {
            if (clipboard.getBlock(point).getBlockType().getMaterial().isAir()) {
                continue;
            }
            blockCount++;
            if (blockCount > work.maxBlocks()) {
                throw new GuildWorkSchematicException("Guild Works schematic " + work.schematicPath()
                        + " has more than " + work.maxBlocks() + " non-air blocks.");
            }
            blocks.add(new GuildWorkBlockOffset(
                    point.x() - origin.x(),
                    point.y() - origin.y(),
                    point.z() - origin.z()
            ));
        }
        if (blocks.isEmpty()) {
            throw new GuildWorkSchematicException("Guild Works schematic " + work.schematicPath() + " has no non-air blocks.");
        }
        return new GuildWorkSchematicPreview(blocks, blockCount);
    }

    private Clipboard loadClipboard(GuildWorkDefinition work) {
        File file = schematicFile(work.schematicPath());
        if (!file.isFile()) {
            throw new GuildWorkSchematicException("Missing Guild Works schematic: " + file.getPath());
        }
        ClipboardFormat format = ClipboardFormats.findByFile(file);
        if (format == null) {
            throw new GuildWorkSchematicException("Unsupported Guild Works schematic format: " + file.getPath());
        }
        try (ClipboardReader reader = format.getReader(new FileInputStream(file))) {
            return reader.read();
        } catch (IOException ex) {
            throw new GuildWorkSchematicException("Could not read Guild Works schematic: " + file.getPath(), ex);
        }
    }

    private File schematicFile(String schematicPath) {
        Path path = Path.of(schematicPath);
        if (path.isAbsolute()) {
            return path.toFile();
        }
        return plugin.getDataFolder().toPath().resolve(schematicPath).normalize().toFile();
    }
}
