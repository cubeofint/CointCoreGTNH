package coint.client;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.item.ItemStack;
import net.minecraft.network.NetworkManager;

import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

import coint.cluster.InventoryNetwork;
import coint.cluster.InventoryNetwork.OwnUpdate;
import coint.cluster.InventoryNetwork.SlotPreview;
import coint.cluster.InventorySection;

public final class GuiClusterInventory extends GuiScreen {

    private static final int TABS_PER_PAGE = 3;
    private static final int PANEL_HEIGHT = 234;
    private static final int GRID_HEIGHT = 99;
    private static final int SECTION_BUTTON = 100, OWN_SECTION_BUTTON = 120;
    private static final int REFRESH = 200, PREVIOUS = 201, NEXT = 202, NATIVE = 203;
    private static final String[] TAB_LABELS = { "Вещи", "Эндер", "Baubles", "GC", "TiC", "Личн.", "AB" };

    private final NetworkManager connection;
    private final Pane target = new Pane(0);
    private final Pane own = new Pane(InventoryNetwork.OWN_SLOTS);
    private final Map<Integer, String> buttonHints = new HashMap<>();
    private InventoryNetwork.Update update;
    private UUID ownRevision;
    private String message = "";
    private int page, selected = -1;
    private boolean waiting;
    private int x, y, panelWidth;

    private GuiClusterInventory(NetworkManager connection, InventoryNetwork.Update update) {
        this.connection = connection;
        page = update.node / TABS_PER_PAGE;
        apply(update);
    }

    public static void receive(NetworkManager connection, InventoryNetwork.Update update) {
        Minecraft mc = Minecraft.getMinecraft();
        mc.func_152344_a(() -> {
            if (!connected(mc, connection)) return;
            if (update.open) mc.displayGuiScreen(new GuiClusterInventory(connection, update));
            else if (mc.currentScreen instanceof GuiClusterInventory screen
                && screen.matches(connection, update.view)) {
                    screen.apply(update);
                    screen.initGui();
                }
        });
    }

    public static void receiveOwn(NetworkManager connection, OwnUpdate update) {
        Minecraft mc = Minecraft.getMinecraft();
        mc.func_152344_a(() -> {
            if (connected(mc, connection) && mc.currentScreen instanceof GuiClusterInventory screen
                && screen.matches(connection, update.view)) {
                screen.applyOwn(update);
                screen.initGui();
            }
        });
    }

    private static boolean connected(Minecraft mc, NetworkManager manager) {
        return mc.thePlayer != null && mc.getNetHandler() != null
            && manager.isChannelOpen()
            && mc.getNetHandler()
                .getNetworkManager() == manager;
    }

    private boolean matches(NetworkManager manager, UUID view) {
        return connection == manager && update.view.equals(view) && !update.ended;
    }

    private void apply(InventoryNetwork.Update next) {
        update = next;
        waiting = next.busy;
        selected = -1;
        message = next.message;
        try {
            target.apply(next.section, next.slots);
        } catch (IOException | RuntimeException e) {
            target.preview = null;
            message = "Инвентарь не отобразился. Нажмите «Обновить».";
        }
    }

    private void applyOwn(OwnUpdate next) {
        ownRevision = next.revision;
        if (!next.message.isEmpty() || waiting) message = next.message;
        selected = -1;
        waiting = false;
        try {
            own.apply(next.section, next.slots);
        } catch (IOException | RuntimeException e) {
            own.preview = null;
            message = "Ваш инвентарь не отобразился. Нажмите «Обновить».";
        }
    }

    @Override
    public void initGui() {
        boolean split = ownRevision != null;
        panelWidth = Math.min(split ? 424 : 318, width - 12);
        x = (width - panelWidth) / 2;
        y = Math.max(2, (height - PANEL_HEIGHT) / 2);
        buttonList.clear();
        buttonHints.clear();
        nodeButtons();
        int content = panelWidth - 12;
        int paneWidth = split ? (content - 6) / 2 : content;
        target.layout(x + 6, y + 94, paneWidth);
        sectionButtons(target, SECTION_BUTTON);
        if (split) {
            own.layout(x + panelWidth - 6 - paneWidth, y + 94, paneWidth);
            sectionButtons(own, OWN_SECTION_BUTTON);
        }
        addButton(REFRESH, x + 6, y + 194, 75, 18, "Обновить", true);
        if (update.node == 0) {
            addButton(NATIVE, x + panelWidth - 112, y + 194, 106, 18, "Штатное окно", true);
            buttonHints.put(NATIVE, "Открыть окно ServerUtilities на текущей ноде");
        }
    }

    private void nodeButtons() {
        int tabCount = Math.min(TABS_PER_PAGE, update.nodes.size());
        boolean paging = update.nodes.size() > TABS_PER_PAGE;
        int tabsX = x + (paging ? 27 : 6);
        int tabWidth = (panelWidth - (paging ? 54 : 12)) / tabCount;
        for (int i = 0; i < tabCount; i++) {
            int idx = page * TABS_PER_PAGE + i;
            if (idx >= update.nodes.size()) break;
            InventoryNetwork.Node node = update.nodes.get(idx);
            String label = (node.online() ? "" : "§7") + node.name();
            addButton(idx, tabsX + tabWidth * i, y + 20, tabWidth - 2, 19, label, idx != update.node);
        }
        if (paging) {
            addButton(PREVIOUS, x + 6, y + 20, 18, 19, "<", page > 0);
            addButton(NEXT, x + panelWidth - 24, y + 20, 18, 19, ">", (page + 1) * TABS_PER_PAGE < update.nodes.size());
        }
    }

    private void sectionButtons(Pane pane, int firstId) {
        for (InventorySection section : InventorySection.values()) {
            int idx = section.id;
            if (ownRevision == null && idx >= InventorySection.PERSONAL_BACKPACK.id) break;
            int col = idx < 3 ? idx : idx - 3;
            int columns = idx < 3 ? 3 : ownRevision == null ? 2 : 4;
            int left = pane.left + pane.width * col / columns;
            int right = pane.left + pane.width * (col + 1) / columns;
            addButton(
                firstId + idx,
                left,
                y + (idx < 3 ? 55 : 74),
                right - left - 2,
                17,
                ownRevision == null ? section.label : TAB_LABELS[idx],
                section != pane.section);
            buttonHints.put(firstId + idx, section.label);
        }
    }

    @SuppressWarnings("unchecked")
    private void addButton(int id, int x, int y, int width, int height, String label, boolean enabled) {
        GuiButton button = new GuiButton(id, x, y, width, height, fontRendererObj.trimStringToWidth(label, width - 6));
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
            case REFRESH -> request(update.node, target.section);
            case NATIVE -> {
                InventoryNetwork.nativeView(update.view);
                waitForReply("Открываю ServerUtilities…");
            }
            default -> {
                if (button.id >= OWN_SECTION_BUTTON) {
                    InventoryNetwork.selectOwn(update.view, InventorySection.byId(button.id - OWN_SECTION_BUTTON));
                    waitForReply("Читаю ваш инвентарь…");
                } else if (button.id >= SECTION_BUTTON) {
                    request(update.node, InventorySection.byId(button.id - SECTION_BUTTON));
                } else request(button.id, target.section);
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
        drawCenteredString(fontRendererObj, "Инвентарь игрока " + update.target, width / 2, y + 7, 0xFFFFFF);
        String state = target.preview == null ? "Инвентарь игрока"
            : target.preview.online() ? "Игрок на сервере" : "Сохранённые данные";
        drawString(fontRendererObj, state, target.left, y + 43, 0xB4C7DD);
        drawPane(target);
        if (ownRevision != null) {
            drawString(fontRendererObj, "Мой инвентарь", own.left, y + 43, 0xB4C7DD);
            drawPane(own);
        }
        String status = message.isEmpty() ? "Выбери предмет и слот. ПКМ в слоте назначения — половина." : message;
        @SuppressWarnings("unchecked")
        List<String> lines = fontRendererObj.listFormattedStringToWidth(status, panelWidth - 12);
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            drawString(fontRendererObj, lines.get(i), x + 6, y + 215 + 9 * i, message.isEmpty() ? 0xA1ADBA : 0xFFE0A6);
        }
        super.drawScreen(mouseX, mouseY, partialTicks);
        if (waiting) return;
        int hovered = slotAt(mouseX, mouseY);
        if (hovered >= 0) {
            SlotPreview cell = cell(hovered);
            if (cell.stack() != null) renderToolTip(cell.stack(), mouseX, mouseY);
            else if (cell.occupied()) tooltip("Предмет не распознан", mouseX, mouseY);
            return;
        }
        if (lines.size() > 2 && mouseX >= x
            && mouseX < x + panelWidth
            && mouseY >= y + 214
            && mouseY < y + PANEL_HEIGHT) {
            drawHoveringText(lines, mouseX, mouseY, fontRendererObj);
            return;
        }
        for (Object element : buttonList) {
            GuiButton button = (GuiButton) element;
            String hint = buttonHints.get(button.id);
            if (hint != null && button.func_146115_a()) {
                tooltip(hint, mouseX, mouseY);
                return;
            }
        }
    }

    private void tooltip(String text, int mouseX, int mouseY) {
        drawHoveringText(Collections.singletonList(text), mouseX, mouseY, fontRendererObj);
    }

    private void drawPane(Pane pane) {
        if (pane.preview == null) {
            if (!waiting) drawCenteredString(
                fontRendererObj,
                "Раздел недоступен",
                pane.left + pane.width / 2,
                pane.top + 30,
                0xA1ADBA);
            return;
        }
        for (int i = 0; i < pane.preview.slots().length; i++) {
            if (!pane.visible(i)) continue;
            int sx = pane.slotX(i), sy = pane.slotY(i);
            boolean marked = i + pane.offset == selected;
            drawRect(sx, sy, sx + pane.size - 1, sy + pane.size - 1, marked ? 0xFF536983 : 0xFF2D3440);
        }
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        RenderHelper.enableGUIStandardItemLighting();
        for (int i = 0; i < pane.preview.slots().length; i++) {
            if (!pane.visible(i)) continue;
            SlotPreview cell = pane.preview.slots()[i];
            int sx = pane.slotX(i), sy = pane.slotY(i);
            int inset = pane.size > 16 ? 1 : 0;
            if (cell.stack() != null) {
                renderStack(cell.stack(), sx + inset, sy + inset, pane.size);
            } else if (cell.occupied()) {
                fontRendererObj.drawStringWithShadow("?", sx + 5, sy + 4, 0xFFAA77);
            }
        }
        RenderHelper.disableStandardItemLighting();
        GL11.glDisable(GL11.GL_DEPTH_TEST);
    }

    private void renderStack(ItemStack stack, int x, int y, int size) {
        GL11.glPushMatrix();
        GL11.glTranslatef(x, y, 0);
        if (size < 16) GL11.glScalef(size / 16F, size / 16F, 1);
        itemRender.renderItemAndEffectIntoGUI(fontRendererObj, mc.getTextureManager(), stack, 0, 0);
        itemRender.renderItemOverlayIntoGUI(fontRendererObj, mc.getTextureManager(), stack, 0, 0, null);
        GL11.glPopMatrix();
    }

    private SlotPreview cell(int slot) {
        Pane pane = slot >= own.offset ? own : target;
        return pane.preview.slots()[slot - pane.offset];
    }

    private int slotAt(int mouseX, int mouseY) {
        int slot = target.slotAt(mouseX, mouseY);
        return slot >= 0 || ownRevision == null ? slot : own.slotAt(mouseX, mouseY);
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
        SlotPreview cell = cell(slot);
        if (cell.occupied() && cell.stack() == null) return;
        if (selected < 0) {
            if (cell.stack() != null) selected = slot;
            return;
        }
        if (selected >= own.offset || slot >= own.offset) InventoryNetwork
            .moveOwn(update.view, ownRevision, own.section, target.section, update.node, selected, slot, button == 1);
        else InventoryNetwork.move(update.view, update.node, target.section, selected, slot, button == 1);
        waitForReply("Сохраняю изменение…");
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int wheel = Mouse.getEventDWheel();
        if (wheel == 0 || waiting) return;
        int mx = Mouse.getEventX() * width / mc.displayWidth;
        int my = height - Mouse.getEventY() * height / mc.displayHeight - 1;
        if (ownRevision != null && own.contains(mx, my)) own.scroll(wheel);
        else if (target.contains(mx, my)) target.scroll(wheel);
    }

    @Override
    public void onGuiClosed() {
        if (connection.isChannelOpen() && !update.ended) InventoryNetwork.close(update.view);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    private static final class Pane {

        final int offset;
        InventorySection section = InventorySection.MAIN;
        InventoryNetwork.Preview preview;
        int left, top, width, size;
        int layoutX, layoutY, layoutWidth, layoutHeight, scroll;

        Pane(int offset) {
            this.offset = offset;
        }

        void apply(InventorySection section, byte[] slots) throws IOException {
            if (this.section != section) scroll = 0;
            this.section = section;
            preview = InventoryNetwork.readPreview(slots, section);
        }

        void layout(int left, int top, int width) {
            this.left = left;
            this.top = top;
            this.width = width;
            size = Math.max(1, Math.min(18, width / 9));
            if (preview == null || !section.modded()) return;
            layoutX = layoutY = Integer.MAX_VALUE;
            int right = 0, bottom = 0;
            for (SlotPreview slot : preview.slots()) {
                if (!slot.available()) continue;
                layoutX = Math.min(layoutX, slot.x());
                layoutY = Math.min(layoutY, slot.y());
                right = Math.max(right, slot.x() + 18);
                bottom = Math.max(bottom, slot.y() + 18);
            }
            layoutWidth = Math.max(0, right - layoutX) * size / 18;
            layoutHeight = Math.max(0, bottom - layoutY) * size / 18;
            scroll = Math.min(scroll, maxScroll());
        }

        int slotX(int slot) {
            if (section.modded())
                return left + (width - layoutWidth) / 2 + (preview.slots()[slot].x() - layoutX) * size / 18;
            return left + (width - 9 * size) / 2
                + (section == InventorySection.MAIN && slot >= 36 ? 44 - slot : slot % 9) * size;
        }

        int slotY(int slot) {
            if (section.modded()) return top + (preview.slots()[slot].y() - layoutY) * size / 18 - scroll;
            if (section == InventorySection.ENDER) return top + slot / 9 * size;
            if (slot < 9) return top + 4 * size + 6;
            if (slot < 36) return top + slot / 9 * size + 2;
            return top;
        }

        boolean visible(int slot) {
            if (!preview.slots()[slot].available()) return false;
            int sx = slotX(slot), sy = slotY(slot);
            return sx >= left && sx + size <= left + width && sy >= top && sy + size <= top + GRID_HEIGHT;
        }

        int slotAt(int mx, int my) {
            if (preview == null || !contains(mx, my)) return -1;
            for (int i = 0; i < preview.slots().length; i++) {
                if (!visible(i)) continue;
                int sx = slotX(i), sy = slotY(i);
                if (mx >= sx && mx < sx + size && my >= sy && my < sy + size) return i + offset;
            }
            return -1;
        }

        boolean contains(int mx, int my) {
            return mx >= left && mx < left + width && my >= top && my < top + GRID_HEIGHT;
        }

        void scroll(int wheel) {
            if (section.modded() && preview != null) {
                scroll = Math.max(0, Math.min(maxScroll(), scroll - Integer.signum(wheel) * size));
            }
        }

        private int maxScroll() {
            return Math.max(0, layoutHeight - GRID_HEIGHT / size * size);
        }
    }
}
