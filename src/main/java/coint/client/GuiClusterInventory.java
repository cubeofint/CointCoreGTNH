package coint.client;

import java.io.IOException;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.item.ItemStack;
import net.minecraft.network.NetworkManager;

import org.lwjgl.opengl.GL11;

import coint.cluster.InventoryNetwork;

public final class GuiClusterInventory extends GuiScreen {

    private static final int TABS_PER_PAGE = 3;
    private static final int SLOT = 18;
    private static final int PANEL_HEIGHT = 207;
    private static final int MAIN = 100, ENDER = 101, REFRESH = 102, PREVIOUS = 103, NEXT = 104;

    private final NetworkManager connection;
    private InventoryNetwork.Update update;
    private InventoryNetwork.Preview preview;
    private String message;
    private int page, selected = -1;
    private boolean waiting;
    private int x, y, panelWidth, gridX;

    private GuiClusterInventory(NetworkManager connection, InventoryNetwork.Update update) {
        this.connection = connection;
        this.update = update;
        page = update.node / TABS_PER_PAGE;
        apply(update);
    }

    public static void receive(NetworkManager connection, InventoryNetwork.Update update) {
        Minecraft mc = Minecraft.getMinecraft();
        mc.func_152344_a(() -> {
            if (mc.thePlayer == null || mc.getNetHandler() == null
                || !connection.isChannelOpen()
                || mc.getNetHandler()
                    .getNetworkManager() != connection)
                return;
            if (update.open) mc.displayGuiScreen(new GuiClusterInventory(connection, update));
            else if (mc.currentScreen instanceof GuiClusterInventory screen && screen.connection == connection
                && screen.update.view.equals(update.view)) {
                    screen.apply(update);
                    screen.initGui();
                }
        });
    }

    private void apply(InventoryNetwork.Update next) {
        update = next;
        waiting = next.busy;
        selected = -1;
        message = next.message;
        try {
            preview = InventoryNetwork.readPreview(next.slots, next.ender);
        } catch (IOException | RuntimeException e) {
            preview = null;
            message = "Инвентарь не отобразился. Нажмите «Обновить».";
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public void initGui() {
        panelWidth = Math.min(318, width - 12);
        x = (width - panelWidth) / 2;
        y = Math.max(2, (height - PANEL_HEIGHT) / 2);
        gridX = x + (panelWidth - SLOT * 9) / 2;
        buttonList.clear();
        int tabCount = Math.min(TABS_PER_PAGE, update.nodes.size());
        boolean paging = update.nodes.size() > TABS_PER_PAGE;
        int tabsX = x + (paging ? 27 : 8);
        int tabWidth = (panelWidth - (paging ? 54 : 16)) / tabCount;
        for (int i = 0; i < tabCount; i++) {
            int idx = page * TABS_PER_PAGE + i;
            if (idx >= update.nodes.size()) break;
            InventoryNetwork.Node node = update.nodes.get(idx);
            String label = (node.online() ? "" : "§7") + node.name();
            addButton(idx, tabsX + tabWidth * i, y + 22, tabWidth - 3, label, idx != update.node);
        }
        if (paging) {
            addButton(PREVIOUS, x + 7, y + 22, 18, "<", page > 0);
            addButton(NEXT, x + panelWidth - 25, y + 22, 18, ">", (page + 1) * TABS_PER_PAGE < update.nodes.size());
        }
        int sectionWidth = (panelWidth - 16) / 3;
        addButton(MAIN, x + 8, y + 43, sectionWidth - 3, "Инвентарь", update.ender);
        addButton(ENDER, x + 8 + sectionWidth, y + 43, sectionWidth - 3, "Эндер-сундук", !update.ender);
        addButton(REFRESH, x + 8 + sectionWidth * 2, y + 43, sectionWidth - 3, "Обновить", true);
    }

    @SuppressWarnings("unchecked")
    private void addButton(int id, int x, int y, int width, String label, boolean enabled) {
        GuiButton button = new GuiButton(id, x, y, width, 19, fontRendererObj.trimStringToWidth(label, width - 8));
        button.enabled = enabled && !waiting && !update.ended;
        buttonList.add(button);
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (waiting || update.ended) return;
        switch (button.id) {
            case PREVIOUS, NEXT -> {
                page += button.id == PREVIOUS ? -1 : 1;
                initGui();
            }
            case MAIN, ENDER, REFRESH -> request(
                update.node,
                button.id == ENDER || button.id == REFRESH && update.ender);
            default -> request(button.id, update.ender);
        }
    }

    private void request(int node, boolean ender) {
        InventoryNetwork.request(update.view, node, ender);
        waitForReply("Читаю инвентарь…");
    }

    private void waitForReply(String status) {
        selected = -1;
        waiting = true;
        message = status;
        initGui();
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        drawDefaultBackground();
        drawRect(x, y, x + panelWidth, y + PANEL_HEIGHT, 0xEE1B2028);
        drawCenteredString(fontRendererObj, "Инвентарь игрока " + update.target, width / 2, y + 8, 0xFFFFFF);
        if (preview != null) {
            drawString(
                fontRendererObj,
                preview.online() ? "Игрок на сервере" : "Сохранённые данные",
                x + 8,
                y + 67,
                0xB4C7DD);
            if (preview.simplified()) {
                drawString(
                    fontRendererObj,
                    "Краткий вид",
                    x + panelWidth - 8 - fontRendererObj.getStringWidth("Краткий вид"),
                    y + 67,
                    0xE4C37F);
            }
            if (!update.ender && !waiting) {
                drawString(
                    fontRendererObj,
                    "Броня",
                    gridX + 4 * SLOT - 6 - fontRendererObj.getStringWidth("Броня"),
                    y + 84,
                    0xB4C7DD);
            }
            if (!waiting) drawSlots();
        }
        if (message.isEmpty()) {
            drawCenteredString(fontRendererObj, "Выберите предмет, затем слот", width / 2, y + 184, 0xBCC5D0);
            drawCenteredString(fontRendererObj, "ЛКМ — переместить, ПКМ — половину", width / 2, y + 195, 0xA1ADBA);
        } else {
            fontRendererObj.drawSplitString(message, x + 8, y + 183, panelWidth - 16, 0xFFE0A6);
        }
        super.drawScreen(mouseX, mouseY, partialTicks);
        int hovered = slotAt(mouseX, mouseY);
        if (hovered >= 0 && !waiting) {
            InventoryNetwork.SlotPreview cell = preview.slots()[hovered];
            if (cell.stack() != null) renderToolTip(cell.stack(), mouseX, mouseY);
            else if (cell.occupied()) {
                drawHoveringText(
                    java.util.Collections.singletonList("Предмет не распознан"),
                    mouseX,
                    mouseY,
                    fontRendererObj);
            }
        }
    }

    private void drawSlots() {
        for (int slot = 0; slot < preview.slots().length; slot++) {
            int sx = slotX(slot), sy = slotY(slot);
            int fill = slot == selected ? 0xFF536983 : 0xFF2D3440;
            drawRect(sx, sy, sx + SLOT - 1, sy + SLOT - 1, fill);
        }
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        RenderHelper.enableGUIStandardItemLighting();
        for (int slot = 0; slot < preview.slots().length; slot++) {
            InventoryNetwork.SlotPreview cell = preview.slots()[slot];
            ItemStack stack = cell.stack();
            int sx = slotX(slot), sy = slotY(slot);
            if (stack != null) {
                itemRender.renderItemAndEffectIntoGUI(fontRendererObj, mc.getTextureManager(), stack, sx + 1, sy + 1);
                itemRender
                    .renderItemOverlayIntoGUI(fontRendererObj, mc.getTextureManager(), stack, sx + 1, sy + 1, null);
            } else if (cell.occupied()) {
                fontRendererObj.drawStringWithShadow("?", sx + 5, sy + 4, 0xFFAA77);
            }
        }
        RenderHelper.disableStandardItemLighting();
        GL11.glDisable(GL11.GL_DEPTH_TEST);
    }

    private int slotX(int slot) {
        return gridX + (!update.ender && slot >= 36 ? 5 + 39 - slot : slot % 9) * SLOT;
    }

    private int slotY(int slot) {
        if (update.ender) return y + 84 + slot / 9 * SLOT;
        if (slot < 9) return y + 158;
        if (slot < 36) return y + 100 + (slot / 9 - 1) * SLOT;
        return y + 79;
    }

    private int slotAt(int mouseX, int mouseY) {
        if (preview != null) for (int slot = 0; slot < preview.slots().length; slot++) {
            int sx = slotX(slot), sy = slotY(slot);
            if (mouseX >= sx && mouseX < sx + SLOT && mouseY >= sy && mouseY < sy + SLOT) return slot;
        }
        return -1;
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int button) {
        super.mouseClicked(mouseX, mouseY, button);
        if (waiting || update.ended || button > 1) return;
        int slot = slotAt(mouseX, mouseY);
        if (slot < 0 || slot == selected) {
            selected = -1;
            return;
        }
        InventoryNetwork.SlotPreview cell = preview.slots()[slot];
        if (cell.occupied() && cell.stack() == null) return;
        if (selected < 0) {
            if (cell.stack() != null) selected = slot;
            return;
        }
        InventoryNetwork.move(update.view, update.node, update.ender, selected, slot, button == 1);
        waitForReply("Сохраняю изменение…");
    }

    @Override
    public void onGuiClosed() {
        if (connection.isChannelOpen() && !update.ended) InventoryNetwork.close(update.view);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
