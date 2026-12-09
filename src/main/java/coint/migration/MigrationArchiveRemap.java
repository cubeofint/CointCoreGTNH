package coint.migration;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import net.minecraft.nbt.NBTTagCompound;

import com.google.common.collect.ImmutableSet;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Applies a registry plan to the unpacked copy before placing any destination files. */
final class MigrationArchiveRemap {

    private static final Set<String> ETHER = ImmutableSet.of("fmap.dat", "node1.dat", "node2.dat");
    private static final Set<String> STACK_FILES = ImmutableSet
        .of(".dat", ".dat_old", ".nbt", ".baub", ".baubback", ".thaum", ".thaumback", ".cosarmor");

    private MigrationArchiveRemap() {}

    static int prepare(File staging, MigrationRegistryRemap plan, MigrationStorage.Session session) throws IOException {
        int changed = 0;
        Path root = staging.toPath();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                session.check();
                String relative = root.relativize(file)
                    .toString()
                    .replace(File.separatorChar, '/');
                try {
                    if (rewrite(file, relative, plan)) changed++;
                } catch (IOException | RuntimeException e) {
                    throw new IOException("Ремап ID в " + relative + ": " + e.getMessage(), e);
                }
            }
        }
        return changed;
    }

    static boolean rewrite(Path file, String relative, MigrationRegistryRemap plan) throws IOException {
        String name = file.getFileName()
            .toString();
        if (relative.equals("migration-manifest.json") || name.equals("personalspace_metadata.cfg")
            || name.equals(".cointcore-move")
            || Files.size(file) == 0) return false;
        // WR-CBE 1.8.4 SaveManager uses these files for frequencies, sector links and block coordinates.
        if (file.getParent()
            .getFileName()
            .toString()
            .equals("RedstoneEther") && ETHER.contains(name)) return false;
        if (name.matches("r\\.-?\\d+\\.-?\\d+\\.mca")) return MigrationRegionRewrite.rewrite(file, plan);
        if (name.endsWith(".json")) return rewriteJson(file, plan);
        int dot = name.lastIndexOf('.');
        if (dot < 0 || !STACK_FILES.contains(
            name.substring(dot)
                .toLowerCase(Locale.ROOT)))
            throw new IOException("Неподдерживаемый тип файла");
        NBTTagCompound nbt;
        int codec;
        try (InputStream input = new BufferedInputStream(Files.newInputStream(file))) {
            input.mark(2);
            int first = input.read(), second = input.read();
            input.reset();
            if (first == 31 && second == 139) codec = 1;
            else if (first == 120) codec = 2;
            else if (first == 10) codec = 0;
            else throw new IOException("Неподдерживаемый формат сохранения");
            nbt = MigrationRegionRewrite.decode(input, codec);
        }
        if (nbt.hasKey("FML", 10)) throw new IOException("Вложенный реестр мира");
        boolean changed = relative.startsWith("cointcore-migration/chunks/") ? plan.chunk(nbt) : plan.tags(nbt);
        if (changed) {
            // This NBT is compared with the source team's consent/wallet snapshots as raw data.
            if (relative.equals(MigrationVending.FILE)) throw new IOException("Кошелёк содержит несовместимые ID");
            Files.write(file, MigrationRegionRewrite.encode(nbt, codec));
        }
        return changed;
    }

    private static boolean rewriteJson(Path file, MigrationRegistryRemap plan) throws IOException {
        JsonElement json;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            json = new JsonParser().parse(reader);
        }
        if (!jsonTags(json, plan)) return false;
        Files.write(
            file,
            json.toString()
                .getBytes(StandardCharsets.UTF_8));
        return true;
    }

    private static boolean jsonTags(JsonElement tag, MigrationRegistryRemap plan) throws IOException {
        boolean changed = false;
        if (tag.isJsonObject()) {
            JsonObject compound = tag.getAsJsonObject();
            for (Map.Entry<String, JsonElement> field : compound.entrySet())
                changed |= jsonTags(field.getValue(), plan);
            changed |= jsonStack(compound, plan);
        } else if (tag.isJsonArray()) {
            for (JsonElement element : tag.getAsJsonArray()) changed |= jsonTags(element, plan);
        }
        return changed;
    }

    private static boolean jsonStack(JsonObject stack, MigrationRegistryRemap plan) throws IOException {
        if (!numeric(stack, "Damage", "Damage:2", "Damage:3")
            || !numeric(stack, "Count", "Count:1", "Count:3", "Cnt", "Cnt:4")) return false;
        String key = numericKey(stack, "idExt", "idExt:3", "id", "id:3", "id:2");
        if (key == null) return false;
        Number value = stack.getAsJsonPrimitive(key)
            .getAsNumber();
        int oldId = value.intValue();
        if (value.doubleValue() != oldId) return false;
        Integer newId = plan.itemId(oldId);
        if (newId == null) return false;
        if (key.equals("id:2") && newId > 31999) throw new IOException("Расширенный ID в короткой JSON-записи");
        stack.addProperty(key, newId);
        return true;
    }

    private static boolean numeric(JsonObject tag, String... names) {
        return numericKey(tag, names) != null;
    }

    private static String numericKey(JsonObject tag, String... names) {
        for (String name : names) {
            JsonElement value = tag.get(name);
            if (value != null && value.isJsonPrimitive()
                && value.getAsJsonPrimitive()
                    .isNumber())
                return name;
        }
        return null;
    }
}
