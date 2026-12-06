package coint.mixin.betterquesting;

import java.util.UUID;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import betterquesting.client.gui2.GuiQuest;
import coint.client.LogisticsPipesNotice;

@Mixin(value = GuiQuest.class, remap = false)
public abstract class MixinGuiQuestLogisticsPipesNotice {

    @Unique
    private static final UUID cointcore$logisticsPipesIntro = UUID.fromString("220faf6f-1f7e-4766-a50d-50326cf1b32c");

    @Shadow
    @Final
    private UUID questID;

    @ModifyExpressionValue(
        method = "addQuestDescPanels",
        at = @At(
            value = "INVOKE",
            target = "Lbetterquesting/api2/utils/QuestTranslation;translateQuestDescription(Ljava/util/UUID;Lbetterquesting/api/questing/IQuest;)Ljava/lang/String;"),
        require = 0)
    private String cointcore$addLogisticsPipesNotice(String description) {
        if (cointcore$logisticsPipesIntro.equals(questID)) {
            return LogisticsPipesNotice.questNotice() + "\n\n" + description;
        }
        return description;
    }
}
