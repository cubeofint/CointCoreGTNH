package coint.migration;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

import cpw.mods.fml.common.Loader;

/** Translates saved Forge IDs by registry name. Operates on detached NBT from the incoming archive. */
final class MigrationRegistryRemap {

    private static final int MAX_BLOCK = 0xff_ffff;
    private static final int SECTION_SIZE = 4096;
    private static final int LEGACY_ITEM_LIMIT = 31999;

    private final Map<Integer, Integer> blocks;
    private final Map<Integer, Integer> items;
    private final boolean extendedIds;

    private MigrationRegistryRemap(Map<Integer, Integer> blocks, Map<Integer, Integer> items, boolean extendedIds) {
        this.blocks = blocks;
        this.items = items;
        this.extendedIds = extendedIds;
    }

    static MigrationRegistryRemap plan(Object source, Map<String, Map<String, Integer>> target, boolean extendedIds)
        throws IOException {
        if (!(source instanceof Map<?, ?>registries)) throw new IOException("Нет исходной карты ID");
        return new MigrationRegistryRemap(
            changes(registries.get("blocks"), target.get("blocks"), "блоков", extendedIds ? MAX_BLOCK : 4095),
            changes(
                registries.get("items"),
                target.get("items"),
                "предметов",
                extendedIds ? Integer.MAX_VALUE : Short.MAX_VALUE),
            extendedIds);
    }

    static boolean hasExtendedIds() {
        return Loader.isModLoaded("endlessids");
    }

    private static Map<Integer, Integer> changes(Object source, Map<String, Integer> target, String kind, int limit)
        throws IOException {
        if (!(source instanceof Map<?, ?>registry) || registry.isEmpty() || target == null || target.isEmpty())
            throw new IOException("Отсутствует карта ID " + kind);
        Map<Integer, Integer> forward = new HashMap<>(), reverse = new HashMap<>();
        for (Map.Entry<?, ?> entry : registry.entrySet()) {
            if (!(entry.getKey() instanceof String name) || !(entry.getValue() instanceof Number value))
                throw new IOException("Некорректная запись в карте ID " + kind);
            int oldId = value.intValue();
            if (oldId < 0 || value.doubleValue() != oldId) throw new IOException("Некорректный ID " + display(name));
            Integer newId = target.get(name);
            if (newId == null) throw new IOException("На цели отсутствует " + display(name));
            Integer previous = forward.putIfAbsent(oldId, newId);
            Integer reversePrevious = reverse.putIfAbsent(newId, oldId);
            if ((previous != null && !previous.equals(newId)) || (reversePrevious != null && reversePrevious != oldId))
                throw new IOException("Неоднозначная карта ID " + kind + ": " + display(name));
            if (oldId == newId) continue;
            if (newId < 0 || newId > limit) throw new IOException("Неподдерживаемый новый ID " + display(name));
        }
        forward.entrySet()
            .removeIf(
                entry -> entry.getKey()
                    .equals(entry.getValue()));
        return Collections.unmodifiableMap(forward);
    }

    private static String display(String name) {
        return !name.isEmpty() && (name.charAt(0) == 1 || name.charAt(0) == 2) ? name.substring(1) : name;
    }

    int size() {
        return blocks.size() + items.size();
    }

    Integer itemId(int oldId) {
        return items.get(oldId);
    }

    boolean chunk(NBTTagCompound root) throws IOException {
        if (!root.hasKey("Level", 10)) throw new IOException("Нет Level в NBT чанка");
        NBTTagCompound level = root.getCompoundTag("Level");
        if (!level.hasKey("Sections", 9)) throw new IOException("Нет Sections в NBT чанка");
        boolean changed = false;
        if (!blocks.isEmpty()) {
            NBTTagList sections = compounds(level, "Sections");
            for (int i = 0; i < sections.tagCount(); i++) changed |= section(sections.getCompoundTagAt(i));
            NBTTagList ticks = compounds(level, "TileTicks");
            for (int i = 0; i < ticks.tagCount(); i++) changed |= scalar(ticks.getCompoundTagAt(i), "i", blocks);
        }
        return tags(root) | changed;
    }

    private static NBTTagList compounds(NBTTagCompound tag, String key) throws IOException {
        if (!tag.hasKey(key)) return new NBTTagList();
        if (!(tag.getTag(key) instanceof NBTTagList list) || (list.tagCount() > 0 && list.func_150303_d() != 10))
            throw new IOException("Некорректный список NBT " + key);
        return list;
    }

    private boolean section(NBTTagCompound section) throws IOException {
        if (section.hasKey("Blocks16")) {
            byte[] data = array(section, "Blocks16", SECTION_SIZE * 2);
            boolean changed = false;
            for (int i = 0; i < data.length; i += 2) {
                Integer id = blocks.get(((data[i] & 255) << 8) | (data[i + 1] & 255));
                if (id == null) continue;
                if (id > 65535) throw new IOException("ID вне диапазона Blocks16");
                data[i] = (byte) (id >> 8);
                data[i + 1] = (byte) (int) id;
                changed = true;
            }
            return changed;
        }
        if (section.hasKey("AddBlocks2")) throw new IOException("Неподдерживаемый формат секции AddBlocks2");
        byte[] low = array(section, "Blocks", SECTION_SIZE);
        byte[] add = optionalArray(section, "Add", SECTION_SIZE / 2);
        byte[] upper = optionalArray(section, "BlocksB2Hi", SECTION_SIZE / 2);
        byte[] high = optionalArray(section, "BlocksB3", SECTION_SIZE);
        boolean changed = false;
        for (int i = 0; i < SECTION_SIZE; i++) {
            int oldId = (low[i] & 255) | (nibble(add, i) << 8)
                | (nibble(upper, i) << 12)
                | (high == null ? 0 : (high[i] & 255) << 16);
            Integer id = blocks.get(oldId);
            if (id == null) continue;
            low[i] = (byte) (int) id;
            if (add == null && id > 255) add = setArray(section, "Add", SECTION_SIZE / 2);
            if (upper == null && id > 4095) upper = setArray(section, "BlocksB2Hi", SECTION_SIZE / 2);
            if (high == null && (id & 0xff0000) != 0) high = setArray(section, "BlocksB3", SECTION_SIZE);
            if (high != null && upper == null) upper = setArray(section, "BlocksB2Hi", SECTION_SIZE / 2);
            if (upper != null && add == null) add = setArray(section, "Add", SECTION_SIZE / 2);
            putNibble(add, i, id >> 8);
            putNibble(upper, i, id >> 12);
            if (high != null) high[i] = (byte) (id >> 16);
            changed = true;
        }
        return changed;
    }

    private static byte[] optionalArray(NBTTagCompound tag, String key, int length) throws IOException {
        return tag.hasKey(key) ? array(tag, key, length) : null;
    }

    private static byte[] array(NBTTagCompound tag, String key, int length) throws IOException {
        byte[] result = tag.getByteArray(key);
        if (result.length != length) throw new IOException("Некорректный массив блоков " + key);
        return result;
    }

    private static byte[] setArray(NBTTagCompound tag, String key, int length) {
        byte[] data = new byte[length];
        tag.setByteArray(key, data);
        return data;
    }

    private static int nibble(byte[] data, int index) {
        return data == null ? 0 : (data[index / 2] >>> ((index & 1) * 4)) & 15;
    }

    private static void putNibble(byte[] data, int index, int value) {
        if (data == null) return;
        int shift = (index & 1) * 4;
        data[index / 2] = (byte) ((data[index / 2] & ~(15 << shift)) | ((value & 15) << shift));
    }

    boolean tags(NBTBase data) throws IOException {
        boolean changed = false;
        if (data instanceof NBTTagCompound tag) {
            changed = item(tag) | entity(tag);
            for (Object name : tag.func_150296_c()) {
                String key = (String) name;
                changed |= tags(tag.getTag(key));
                if (unhandledId(tag, key)) throw new IOException("Неизвестный формат ссылки на ID: " + key);
            }
        } else if (data instanceof NBTTagList list) {
            if (list.func_150303_d() == 10) {
                for (int i = 0; i < list.tagCount(); i++) changed |= tags(list.getCompoundTagAt(i));
            } else if (list.func_150303_d() == 9) {
                // This Minecraft version has no generic list element accessor.
                NBTBase[] values = new NBTBase[list.tagCount()];
                for (int i = values.length - 1; i >= 0; i--) values[i] = list.removeTag(i);
                for (NBTBase value : values) {
                    changed |= tags(value);
                    list.appendTag(value);
                }
            }
        }
        return changed;
    }

    private boolean item(NBTTagCompound tag) throws IOException {
        if (!tag.hasKey("Count", 99) && !tag.hasKey("Cnt", 99)) return false;
        if (!tag.hasKey("Damage", 99)) {
            String key = tag.hasKey("idExt", 3) ? "idExt" : "id";
            if (tag.hasKey(key, 99) && items.containsKey(tag.getInteger(key)))
                throw new IOException("Предмет с изменившимся ID без поля Damage");
            return false;
        }
        if (tag.hasKey("idExt", 3)) return scalar(tag, "idExt", items);
        if (tag.hasKey("id", 3)) return scalar(tag, "id", items);
        if (!tag.hasKey("id", 2)) return false;
        Integer id = items.get((int) tag.getShort("id"));
        if (id == null) return false;
        if (extendedIds && id > LEGACY_ITEM_LIMIT) {
            tag.setShort("id", (short) 0);
            tag.setInteger("idExt", id);
        } else {
            if (id > Short.MAX_VALUE) throw new IOException("ID предмета не помещается в short");
            tag.setShort("id", (short) (int) id);
        }
        return true;
    }

    private boolean entity(NBTTagCompound tag) throws IOException {
        if (!tag.hasKey("Pos", 9)) return false;
        return switch (tag.getString("id")) {
            case "FallingSand", "minecraft:falling_block" -> scalar(tag, "TileID", blocks)
                | scalar(tag, "Tile", blocks);
            case "Enderman", "minecraft:enderman" -> scalar(tag, "carried", blocks);
            case "Minecart", "MinecartRideable", "MinecartChest", "MinecartFurnace", "MinecartTNT", "MinecartHopper", "MinecartSpawner", "MinecartCommandBlock" -> scalar(
                tag,
                "DisplayTile",
                blocks);
            default -> false;
        };
    }

    private static boolean scalar(NBTTagCompound tag, String key, Map<Integer, Integer> edits) throws IOException {
        if (!tag.hasKey(key, 99)) return false;
        Integer id = edits.get(tag.getInteger(key));
        if (id == null) return false;
        if (tag.hasKey(key, 3)) tag.setInteger(key, id);
        else if (tag.hasKey(key, 2) && id <= 65535) tag.setShort(key, (short) (int) id);
        else if (tag.hasKey(key, 1) && id <= 255) tag.setByte(key, (byte) (int) id);
        else throw new IOException("Новый ID не помещается в NBT " + key);
        return true;
    }

    private boolean unhandledId(NBTTagCompound tag, String key) {
        if (!tag.hasKey(key, 99)) return false;
        int value = tag.getInteger(key);
        String lower = key.toLowerCase(Locale.ROOT)
            .replace("_", "")
            .replace("-", "")
            .replace(".", "");
        if (lower.endsWith("blockid")) return blocks.containsKey(value);
        if (lower.endsWith("itemid")) return items.containsKey(value);
        return switch (lower) {
            case "camoid", "facadeid", "materialid", "tileid" -> !(lower.equals("tileid") && tag.hasKey("Pos", 9)
                && ("FallingSand".equals(tag.getString("id")) || "minecraft:falling_block".equals(tag.getString("id"))))
                && blocks.containsKey(value);
            case "itemid", "itemnumericid" -> items.containsKey(value);
            default -> false;
        };
    }
}
