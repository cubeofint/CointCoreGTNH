package coint.client;

import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.StatCollector;
import net.minecraftforge.event.entity.player.ItemTooltipEvent;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.registry.GameRegistry;
import cpw.mods.fml.common.registry.GameRegistry.UniqueIdentifier;

public final class LogisticsPipesNotice {

    @SubscribeEvent
    public void onTooltip(ItemTooltipEvent event) {
        Item item = event.itemStack.getItem();
        if (item == null) {
            return;
        }

        UniqueIdentifier id = GameRegistry.findUniqueIdentifierFor(item);
        if (id == null || !"LogisticsPipes".equalsIgnoreCase(id.modId)) {
            return;
        }

        // Pipes implement placement directly instead of using ItemBlock.
        if (item instanceof ItemBlock || "logisticspipes.items.ItemLogisticsPipe".equals(
            item.getClass()
                .getName())) {
            event.toolTip.add(EnumChatFormatting.RED + placementNotice());
            event.toolTip.add(EnumChatFormatting.RED + reason());
        }
    }

    public static String questNotice() {
        return EnumChatFormatting.RED + placementNotice() + " " + reason() + EnumChatFormatting.RESET;
    }

    private static String placementNotice() {
        return StatCollector.translateToLocal("cointcore.logisticspipes.placement_denied");
    }

    private static String reason() {
        return StatCollector.translateToLocal("cointcore.logisticspipes.placement_reason");
    }
}
