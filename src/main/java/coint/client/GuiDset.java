package coint.client;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.init.Blocks;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.network.NetworkManager;

import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import com.github.bsideup.jabel.Desugar;

import coint.commands.privilege.DsetNetwork;
import coint.commands.privilege.DsetNetwork.Action;
import coint.commands.privilege.DsetNetwork.PaletteBlock;
import coint.commands.privilege.DsetNetwork.State;

public final class GuiDset extends GuiScreen {

    private static final int PANEL = 0xEE1B2028;
    private static final int SLOT = 0xFF2D3440;
    private static final int HOVER = 0xFF425264;
    private static final int SELECTED = 0xFF536983;
    private static final int ACCENT = 0x78DACC;
    private static final int MUTED = 0xBEC7D5;
    private static final int CELL_SIZE = 20;

    private static WeakReference<NetworkManager> permitted = new WeakReference<>(null);

    private final GuiWorldTravelScreen parent;
    private final List<Choice> palette;
    private List<Choice> filtered;
    private State state;
    private Choice selected;
    private String message = "";
    private GuiTextField search;
    private GuiButton prev, next, pointOne, pointTwo, fill, stop, undo;
    private int page, waitingTicks;
    private int x, y, panelWidth, panelHeight, columns, rows, gridX, gridY, gridBottom;

    private GuiDset(GuiWorldTravelScreen parent, DsetNetwork.Update update) {
        this.parent = parent;
        palette = choices(update.palette);
        filtered = palette;
        apply(update);
    }

    public static boolean available() {
        Minecraft mc = Minecraft.getMinecraft();
        NetworkManager manager = permitted.get();
        return DsetNetwork.supported(manager) && mc.getNetHandler() != null
            && mc.getNetHandler()
                .getNetworkManager() == manager;
    }

    static void requestOpen() {
        if (available()) DsetNetwork.request(Action.OPEN, "", 0);
    }

    public static void receive(NetworkManager connection, DsetNetwork.Update update) {
        Minecraft mc = Minecraft.getMinecraft();
        mc.func_152344_a(() -> {
            if (mc.thePlayer == null || mc.getNetHandler() == null
                || mc.getNetHandler()
                    .getNetworkManager() != connection
                || !connection.isChannelOpen()) return;
            permitted = new WeakReference<>(update.available ? connection : null);
            if (update.open && update.state != null && mc.currentScreen instanceof GuiWorldTravelScreen screen) {
                mc.displayGuiScreen(new GuiDset(screen, update));
            } else if (mc.currentScreen instanceof GuiDset screen) {
                screen.apply(update);
            }
        });
    }

    private void apply(DsetNetwork.Update update) {
        state = update.state;
        waitingTicks = 0;
        message = update.message;
    }

    @Override
    public void initGui() {
        panelWidth = Math.min(350, width - 16);
        columns = Math.max(1, (panelWidth - 24) / CELL_SIZE);
        rows = Math.max(1, Math.min(7, (height - 194) / CELL_SIZE));
        panelHeight = 186 + rows * CELL_SIZE;
        x = (width - panelWidth) / 2;
        y = (height - panelHeight) / 2;
        gridX = (width - columns * CELL_SIZE) / 2;
        gridY = y + 50;
        gridBottom = gridY + rows * CELL_SIZE;

        String query = search == null ? "" : search.getText();
        search = new GuiTextField(fontRendererObj, x + 49, y + 30, panelWidth - 61, 14);
        search.setMaxStringLength(64);
        search.setText(query);
        Keyboard.enableRepeatEvents(true);

        buttonList.clear();
        buttonList.add(new GuiButton(0, x + panelWidth - 66, y + 7, 54, 18, "Назад"));
        prev = button(1, width / 2 - 72, gridBottom + 3, 32, "<");
        next = button(2, width / 2 + 40, gridBottom + 3, 32, ">");
        int half = (panelWidth - 30) / 2;
        pointOne = button(3, x + 12, gridBottom + 40, half, "Точка 1");
        pointTwo = button(4, x + panelWidth - 12 - half, gridBottom + 40, half, "Точка 2");
        int third = (panelWidth - 36) / 3;
        fill = button(5, x + 12, gridBottom + 89, third, "Заполнить");
        stop = button(6, x + 18 + third, gridBottom + 89, third, "Остановить");
        undo = button(7, x + 24 + 2 * third, gridBottom + 89, third, "Отменить");
        page = Math.min(page, pages() - 1);
        updateButtons();
    }

    private GuiButton button(int id, int x, int y, int width, String label) {
        GuiButton button = new GuiButton(id, x, y, width, 18, label);
        buttonList.add(button);
        return button;
    }

    @Override
    public void updateScreen() {
        search.updateCursorCounter();
        if (waitingTicks > 0 && --waitingTicks == 0) message = "Сервер пока не ответил";
        updateButtons();
    }

    private void updateButtons() {
        prev.enabled = page > 0;
        next.enabled = page + 1 < pages();
        boolean ready = available() && state != null && waitingTicks == 0;
        boolean idle = ready && !state.active();
        pointOne.enabled = idle;
        pointTwo.enabled = idle;
        fill.enabled = idle && selected != null && state.volume() > 0 && state.volume() <= state.limit();
        undo.enabled = idle && state.canUndo();
        stop.enabled = ready && state.active();
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        switch (button.id) {
            case 0 -> mc.displayGuiScreen(parent);
            case 1 -> changePage(-1);
            case 2 -> changePage(1);
            case 3 -> request(Action.POS1);
            case 4 -> request(Action.POS2);
            case 5 -> request(Action.FILL);
            case 6 -> request(Action.CANCEL);
            case 7 -> request(Action.UNDO);
        }
    }

    private void request(Action action) {
        if (!available() || waitingTicks > 0) return;
        if (action == Action.FILL) DsetNetwork.request(action, selected.id(), selected.meta());
        else DsetNetwork.request(action, "", 0);
        waitingTicks = 100;
        message = "";
        updateButtons();
    }

    @Override
    protected void keyTyped(char character, int key) {
        if (search.textboxKeyTyped(character, key)) {
            String query = search.getText()
                .trim()
                .toLowerCase(Locale.ROOT);
            filtered = palette.stream()
                .filter(
                    choice -> choice.name()
                        .toLowerCase(Locale.ROOT)
                        .contains(query)
                        || choice.id()
                            .toLowerCase(Locale.ROOT)
                            .contains(query))
                .collect(Collectors.toList());
            page = 0;
            updateButtons();
            return;
        }
        super.keyTyped(character, key);
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int button) {
        search.mouseClicked(mouseX, mouseY, button);
        super.mouseClicked(mouseX, mouseY, button);
        if (button != 0) return;
        Choice choice = hoveredChoice(mouseX, mouseY);
        if (choice != null) {
            selected = choice;
            updateButtons();
        }
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel == 0) return;
        int mx = Mouse.getEventX() * width / mc.displayWidth;
        int my = height - Mouse.getEventY() * height / mc.displayHeight - 1;
        if (overGrid(mx, my)) changePage(wheel > 0 ? -1 : 1);
    }

    private void changePage(int change) {
        page = Math.max(0, Math.min(pages() - 1, page + change));
        updateButtons();
    }

    private int pages() {
        int perPage = columns * rows;
        return Math.max(1, (filtered.size() + perPage - 1) / perPage);
    }

    private boolean overGrid(int mx, int my) {
        return mx >= gridX && mx < gridX + columns * CELL_SIZE && my >= gridY && my < gridBottom;
    }

    private Choice hoveredChoice(int mouseX, int mouseY) {
        if (!overGrid(mouseX, mouseY)) return null;
        int column = (mouseX - gridX) / CELL_SIZE;
        int row = (mouseY - gridY) / CELL_SIZE;
        int index = (page * rows + row) * columns + column;
        return index < filtered.size() ? filtered.get(index) : null;
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        drawRect(x, y, x + panelWidth, y + panelHeight, PANEL);
        drawRect(x, y, x + panelWidth, y + 1, 0xFF78DACC);
        drawCenteredString(fontRendererObj, "Стройка", width / 2, y + 12, 0xFFFFFF);
        fontRendererObj.drawStringWithShadow("Поиск", x + 12, y + 34, MUTED);
        search.drawTextBox();

        Choice hover = hoveredChoice(mouseX, mouseY);
        drawPalette(hover);
        if (filtered.isEmpty()) drawCenteredString(fontRendererObj, "Блоки не найдены", width / 2, gridY + 5, MUTED);
        drawCenteredString(fontRendererObj, (page + 1) + " / " + pages(), width / 2, gridBottom + 9, MUTED);
        String block = selected == null ? "Выберите блок" : selected.name();
        drawCenteredString(fontRendererObj, trim(block), width / 2, gridBottom + 26, selected == null ? MUTED : ACCENT);

        int[] first = state == null ? null : state.first();
        int[] second = state == null ? null : state.second();
        drawCenteredString(
            fontRendererObj,
            point(first),
            pointOne.xPosition + (panelWidth - 30) / 4,
            gridBottom + 62,
            MUTED);
        drawCenteredString(
            fontRendererObj,
            point(second),
            pointTwo.xPosition + (panelWidth - 30) / 4,
            gridBottom + 62,
            MUTED);
        if (state != null) {
            boolean tooLarge = state.volume() > state.limit();
            String volume = String.format(Locale.ROOT, "%,d / %,d блоков", state.volume(), state.limit())
                .replace(',', ' ');
            drawCenteredString(
                fontRendererObj,
                tooLarge ? "Лимит превышен" : volume,
                width / 2,
                gridBottom + 75,
                tooLarge ? 0xFF9C81 : MUTED);
        }
        if (!message.isEmpty()) {
            List<String> lines = fontRendererObj.listFormattedStringToWidth(message, panelWidth - 24);
            for (int i = 0; i < Math.min(2, lines.size()); i++) {
                drawCenteredString(fontRendererObj, lines.get(i), width / 2, gridBottom + 114 + i * 10, MUTED);
            }
        }
        super.drawScreen(mouseX, mouseY, partialTicks);
        if (hover != null) {
            drawHoveringText(
                Arrays.asList(hover.name(), "§7" + hover.id() + ":" + hover.meta()),
                mouseX,
                mouseY,
                fontRendererObj);
        } else if (pointOne.func_146115_a() || pointTwo.func_146115_a()) {
            drawHoveringText(
                Collections.singletonList("Сохранить текущие координаты игрока"),
                mouseX,
                mouseY,
                fontRendererObj);
        }
    }

    private void drawPalette(Choice hover) {
        int start = page * columns * rows;
        int count = Math.min(columns * rows, filtered.size() - start);
        for (int i = 0; i < count; i++) {
            Choice choice = filtered.get(start + i);
            int sx = gridX + (i % columns) * CELL_SIZE;
            int sy = gridY + (i / columns) * CELL_SIZE;
            drawRect(
                sx,
                sy,
                sx + CELL_SIZE - 1,
                sy + CELL_SIZE - 1,
                choice == selected ? SELECTED : choice == hover ? HOVER : SLOT);
            if (choice == selected)
                drawRect(sx, sy + CELL_SIZE - 2, sx + CELL_SIZE - 1, sy + CELL_SIZE - 1, 0xFF78DACC);
        }
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        RenderHelper.enableGUIStandardItemLighting();
        for (int i = 0; i < count; i++) {
            Choice choice = filtered.get(start + i);
            int sx = gridX + (i % columns) * CELL_SIZE;
            int sy = gridY + (i / columns) * CELL_SIZE;
            if (choice.stack() != null) {
                itemRender.renderItemAndEffectIntoGUI(
                    fontRendererObj,
                    mc.getTextureManager(),
                    choice.stack(),
                    sx + 1,
                    sy + 1);
            } else {
                drawCenteredString(fontRendererObj, "×", sx + CELL_SIZE / 2, sy + 5, MUTED);
            }
        }
        RenderHelper.disableStandardItemLighting();
        GL11.glDisable(GL11.GL_DEPTH_TEST);
    }

    private String trim(String text) {
        int available = panelWidth - 24;
        if (fontRendererObj.getStringWidth(text) <= available) return text;
        return fontRendererObj.trimStringToWidth(text, available - fontRendererObj.getStringWidth("…")) + "…";
    }

    private static String point(int[] coordinates) {
        return coordinates == null ? "Не задана" : coordinates[0] + ", " + coordinates[1] + ", " + coordinates[2];
    }

    private static List<Choice> choices(List<PaletteBlock> blocks) {
        List<Choice> result = new ArrayList<>();
        for (PaletteBlock entry : blocks) {
            Block block = Block.getBlockFromName(entry.id());
            if (block == Blocks.air && "minecraft:air".equals(entry.id())) {
                result.add(new Choice(entry.id(), 0, "Воздух", null));
                continue;
            }
            if (block == null || block == Blocks.air) continue;
            Item item = Item.getItemFromBlock(block);
            if (item == null) continue;
            List<ItemStack> subtypes = new ArrayList<>();
            item.getSubItems(item, item.getCreativeTab(), subtypes);
            int remaining = entry.metadataMask();
            for (ItemStack stack : subtypes) {
                int meta = stack.getItemDamage();
                if (stack.getItem() != item || meta < 0 || meta > 15 || (remaining & (1 << meta)) == 0) continue;
                result.add(new Choice(entry.id(), meta, stack.getDisplayName(), stack));
                remaining &= ~(1 << meta);
            }
            // Some blocks are hidden from creative search but still have a valid base item.
            if (remaining == entry.metadataMask() && remaining != 0) {
                int meta = Integer.numberOfTrailingZeros(remaining);
                ItemStack stack = new ItemStack(item, 1, meta);
                result.add(new Choice(entry.id(), meta, stack.getDisplayName(), stack));
            }
        }
        return result;
    }

    @Override
    public void onGuiClosed() {
        Keyboard.enableRepeatEvents(false);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    @Desugar
    private record Choice(String id, int meta, String name, ItemStack stack) {}
}
