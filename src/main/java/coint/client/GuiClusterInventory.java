package coint.client;

import java.io.IOException;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.item.ItemStack;
import net.minecraft.network.NetworkManager;

import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import coint.cluster.InventoryNetwork;
import coint.cluster.InventorySection;

public final class GuiClusterInventory extends GuiScreen {

    private static final int TABS_PER_PAGE = 3;
    private static final int SLOT = 18;
    private static final int PANEL_HEIGHT = 228;
    private static final int GRID_TOP = 100, GRID_BOTTOM = 199;
    private static final int SECTION_BUTTON = 100, REFRESH = 105, PREVIOUS = 106, NEXT = 107, NATIVE = 108;

    private final NetworkManager connection;
    private InventoryNetwork.Update update;
    private InventoryNetwork.Preview preview;
    private String message;
    private int page, selected = -1;
    private boolean waiting;
    private int x, y, panelWidth, gridX;
    private int layoutLeft, layoutTop, layoutWidth, layoutHeight, scroll;
    private GuiButton nativeButton;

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
            preview = InventoryNetwork.readPreview(next.slots, next.section);
            layoutSlots();
        } catch (IOException | RuntimeException e) {
            preview = null;
            message = "Инвентарь не отобразился. Нажмите «Обновить».";
        }
    }

    private void layoutSlots() {
        scroll = 0;
        if (preview == null || !update.section.modded()) return;
        int right = 0, bottom = 0;
        layoutLeft = layoutTop = Integer.MAX_VALUE;
        for (InventoryNetwork.SlotPreview slot : preview.slots()) {
            if (!slot.available()) continue;
            layoutLeft = Math.min(layoutLeft, slot.x());
            layoutTop = Math.min(layoutTop, slot.y());
            right = Math.max(right, slot.x() + SLOT);
            bottom = Math.max(bottom, slot.y() + SLOT);
        }
        layoutWidth = Math.max(0, right - layoutLeft);
        layoutHeight = Math.max(0, bottom - layoutTop);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void initGui() {
        panelWidth = Math.min(318, width - 12);
        x = (width - panelWidth) / 2;
        y = Math.max(2, (height - PANEL_HEIGHT) / 2);
        gridX = x + (panelWidth - SLOT * 9) / 2;
        buttonList.clear();
        nativeButton = null;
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
        addSection(InventorySection.MAIN, x + 8, y + 43, sectionWidth - 3);
        addSection(InventorySection.ENDER, x + 8 + sectionWidth, y + 43, sectionWidth - 3);
        addSection(InventorySection.BAUBLES, x + 8 + sectionWidth * 2, y + 43, sectionWidth - 3);
        int galacticraftWidth = 82, refreshWidth = 68;
        int tinkersWidth = panelWidth - 22 - galacticraftWidth - refreshWidth;
        addSection(InventorySection.GALACTICRAFT, x + 8, y + 64, galacticraftWidth);
        addSection(InventorySection.TINKERS, x + 11 + galacticraftWidth, y + 64, tinkersWidth);
        addButton(REFRESH, x + panelWidth - 8 - refreshWidth, y + 64, refreshWidth, "Обновить", true);
        if (update.node == 0) {
            nativeButton = new GuiButton(NATIVE, x + panelWidth - 117, y + 85, 106, 15, "Штатное окно");
            nativeButton.enabled = !waiting && !update.ended;
            buttonList.add(nativeButton);
        }
    }

    private void addSection(InventorySection section, int x, int y, int width) {
        addButton(SECTION_BUTTON + section.id, x, y, width, section.label, section != update.section);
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
            case REFRESH -> request(update.node, update.section);
            case NATIVE -> {
                InventoryNetwork.nativeView(update.view);
                waitForReply("Открываю ServerUtilities…");
            }
            default -> {
                if (button.id >= SECTION_BUTTON)
                    request(update.node, InventorySection.byId(button.id - SECTION_BUTTON));
                else request(button.id, update.section);
            }
        }
    }

    private void request(int node, InventorySection section) {
        InventoryNetwork.request(update.view, node, section);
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
            String state = preview.online() ? "Игрок на сервере" : "Сохранённые данные";
            drawString(
                fontRendererObj,
                state + (preview.simplified() ? " · краткий вид" : ""),
                x + 8,
                y + 88,
                0xB4C7DD);
            if (update.section == InventorySection.MAIN && !waiting) {
                drawString(
                    fontRendererObj,
                    "Броня",
                    gridX + 4 * SLOT - 6 - fontRendererObj.getStringWidth("Броня"),
                    y + 105,
                    0xB4C7DD);
            }
            if (!waiting) drawSlots();
        }
        if (message.isEmpty()) {
            drawCenteredString(fontRendererObj, "Выберите предмет, затем слот", width / 2, y + 205, 0xBCC5D0);
            drawCenteredString(fontRendererObj, "ЛКМ — переместить, ПКМ — половину", width / 2, y + 216, 0xA1ADBA);
        } else {
            fontRendererObj.drawSplitString(message, x + 8, y + 204, panelWidth - 16, 0xFFE0A6);
        }
        super.drawScreen(mouseX, mouseY, partialTicks);
        if (nativeButton != null && nativeButton.enabled
            && mouseX >= x + panelWidth - 117
            && mouseX < x + panelWidth - 11
            && mouseY >= y + 85
            && mouseY < y + 100) {
            drawHoveringText(
                java.util.Collections.singletonList("Открыть ServerUtilities со своим инвентарём"),
                mouseX,
                mouseY,
                fontRendererObj);
        }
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
            if (!visible(slot)) continue;
            int sx = slotX(slot), sy = slotY(slot);
            int fill = slot == selected ? 0xFF536983 : 0xFF2D3440;
            drawRect(sx, sy, sx + SLOT - 1, sy + SLOT - 1, fill);
        }
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        RenderHelper.enableGUIStandardItemLighting();
        for (int slot = 0; slot < preview.slots().length; slot++) {
            if (!visible(slot)) continue;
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
        if (update.section.modded()) {
            return x + (panelWidth - layoutWidth) / 2 + preview.slots()[slot].x() - layoutLeft;
        }
        return gridX + (update.section == InventorySection.MAIN && slot >= 36 ? 5 + 39 - slot : slot % 9) * SLOT;
    }

    private int slotY(int slot) {
        if (update.section.modded()) return y + GRID_TOP + preview.slots()[slot].y() - layoutTop - scroll;
        if (update.section == InventorySection.ENDER) return y + 105 + slot / 9 * SLOT;
        if (slot < 9) return y + 179;
        if (slot < 36) return y + 121 + (slot / 9 - 1) * SLOT;
        return y + 100;
    }

    private boolean visible(int slot) {
        if (!preview.slots()[slot].available()) return false;
        int top = slotY(slot) - y;
        return top >= GRID_TOP && top + SLOT <= GRID_BOTTOM;
    }

    private int slotAt(int mouseX, int mouseY) {
        if (preview != null) for (int slot = 0; slot < preview.slots().length; slot++) {
            if (!visible(slot)) continue;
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
        InventoryNetwork.move(update.view, update.node, update.section, selected, slot, button == 1);
        waitForReply("Сохраняю изменение…");
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0 && !waiting && preview != null && update.section.modded()) {
            scroll = Math.max(0, Math.min(Math.max(0, layoutHeight - 5 * SLOT), scroll - Integer.signum(wheel) * SLOT));
        }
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
