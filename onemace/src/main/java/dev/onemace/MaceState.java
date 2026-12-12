package dev.onemace;

import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.UUID;

/** Persistent record of which Mace is "the" Mace. Saved as onemace.properties in the world folder. */
final class MaceState {
    enum Kind { NONE, PLAYER, ENTITY }

    UUID id;            // token of the registered Mace, null = no Mace exists
    Kind kind = Kind.NONE;
    UUID owner;         // last known holder (player UUID or item entity UUID)
    int missing;        // consecutive sweeps where the holder was online but no Mace was found
    boolean dirty;
    private Path file;

    void load(MinecraftServer server) {
        file = server.getSavePath(WorldSavePath.ROOT).resolve("onemace.properties");
        id = null; kind = Kind.NONE; owner = null; missing = 0; dirty = false;
        if (!Files.exists(file)) return;
        try (InputStream in = Files.newInputStream(file)) {
            Properties p = new Properties();
            p.load(in);
            String i = p.getProperty("id", "");
            if (!i.isEmpty()) id = UUID.fromString(i);
            kind = Kind.valueOf(p.getProperty("kind", "NONE"));
            String o = p.getProperty("owner", "");
            if (!o.isEmpty()) owner = UUID.fromString(o);
        } catch (Exception e) {
            OneMace.LOG.error("Could not read onemace.properties", e);
        }
    }

    Path file() { return file; }

    void clear() {
        id = null; kind = Kind.NONE; owner = null; missing = 0; dirty = true;
        save();
    }

    void saveIfDirty() {
        if (dirty) save();
    }

    void save() {
        if (file == null) return;
        try (OutputStream out = Files.newOutputStream(file)) {
            Properties p = new Properties();
            p.setProperty("id", id == null ? "" : id.toString());
            p.setProperty("kind", kind.name());
            p.setProperty("owner", owner == null ? "" : owner.toString());
            p.store(out, "One Mace state - delete this file (server stopped) to reset");
            dirty = false;
        } catch (Exception e) {
            OneMace.LOG.error("Could not write onemace.properties", e);
        }
    }
}
