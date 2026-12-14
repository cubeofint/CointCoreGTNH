package coint;

import com.gtnewhorizon.gtnhmixins.builders.IMixins;
import com.gtnewhorizon.gtnhmixins.builders.MixinBuilder;

import cpw.mods.fml.common.Loader;
import cpw.mods.fml.common.ModContainer;
import cpw.mods.fml.common.versioning.DefaultArtifactVersion;

public enum LateMixins implements IMixins {

    AE2FLUIDCRAFT(new MixinBuilder("AE2 Fluid Crafting").addRequiredMod(TargetMod.AE2FLUIDCRAFT)
        .setPhase(Phase.LATE)
        .addCommonMixins("ae2fluidcraft.MixinLevelMaintainerLiteConfirmation")),

    APPLIEDENERGISTICS2(new MixinBuilder("Applied Energistics 2").addRequiredMod(TargetMod.APPLIEDENERGISTICS2)
        .setPhase(Phase.LATE)
        .addCommonMixins(
            "appliedenergistics2.MixinAEBaseTileChunkUnload",
            "appliedenergistics2.MixinGridNodeBatchDestroy",
            "appliedenergistics2.MixinGridConnectionBatchDestroy",
            "appliedenergistics2.MixinTickHandlerUnloadFlush",
            "appliedenergistics2.MixinSlotCraftingTermBatchRefresh",
            "appliedenergistics2.AccessorNetworkMonitor",
            "appliedenergistics2.MixinNetworkMonitorListenerSnapshot",
            "appliedenergistics2.MixinMonitorPassThroughSubscription",
            "appliedenergistics2.MixinPartExportBusOreCache",
            "appliedenergistics2.MixinImportBusProgressGuard",
            "appliedenergistics2.AccessorAdaptorIInventory",
            "appliedenergistics2.MixinPartImportBusBulkTransfer",
            "appliedenergistics2.MixinNetworkInventoryImportTrace",
            "appliedenergistics2.MixinMultiCraftingTrackerRetry",
            "appliedenergistics2.MixinCraftingGridLiteDefault",
            "appliedenergistics2.MixinNetworkStatusLiteConfirmation",
            "appliedenergistics2.MixinSecurityCacheDisabled",
            "appliedenergistics2.MixinWirelessRegistryRemote",
            "appliedenergistics2.MixinGuiBridgeRemote",
            "appliedenergistics2.MixinPacketMonitorableActionRemote",
            "appliedenergistics2.MixinPacketCraftRequestRemote")),

    BACKPACK(new MixinBuilder("Backpacks").addRequiredMod(TargetMod.BACKPACK)
        .setPhase(Phase.LATE)
        .addCommonMixins("backpackmod.MixinContainerAdvancedAudit")),

    BAUBLES(new MixinBuilder("Baubles inventory transfer receipts").addRequiredMod(TargetMod.BAUBLES)
        .setPhase(Phase.LATE)
        .addCommonMixins("baubles.MixinInventoryBaublesTransferReceipts")),

    BETTERQUESTING(new MixinBuilder("BetterQuesting").addRequiredMod(TargetMod.BETTERQUESTING)
        .setPhase(Phase.LATE)
        .addCommonMixins(
            "betterquesting.MixinPartyInstance",
            "betterquesting.MixinRewardItemTeamReward",
            "betterquesting.MixinQuestInstanceGuestReward",
            "betterquesting.MixinQuestCacheUpdateMemo",
            "betterquesting.MixinQuestInstanceStateMemo",
            "betterquesting.MixinBQStandardInventoryThrottle",
            "betterquesting.MixinBQPeriodicCacheRefresh",
            "betterquesting.MixinQuestInstanceProgressSave",
            "betterquesting.MixinTaskBaseProgressSave",
            "betterquesting.MixinTaskProgressableBaseProgressSave")
        .addClientMixins("betterquesting.MixinGuiQuestLogisticsPipesNotice")),

    BLOODMAGIC(new MixinBuilder("BloodMagic").addRequiredMod(TargetMod.BLOODMAGIC)
        .setPhase(Phase.LATE)
        .addCommonMixins(
            "bloodmagic.MixinMeteor",
            "bloodmagic.MixinBoundToolsClaimGuard",
            "bloodmagic.MixinSacrificialDagger",
            "bloodmagic.MixinPlayerSacrificeHandler")),

    BOTANIA(new MixinBuilder("Botania").addRequiredMod(TargetMod.BOTANIA)
        .setPhase(Phase.LATE)
        .addCommonMixins("botania.MixinTileSpreaderChunkGuard", "botania.MixinEntityManaBurstChunkGuard")),

    CROPSNH(new MixinBuilder("CropsNH").addRequiredMod(TargetMod.CROPSNH)
        .setPhase(Phase.LATE)
        .addCommonMixins("cropsnh.MixinCropStickPhase")),

    ENDERIO(new MixinBuilder("EnderIO").addRequiredMod(TargetMod.ENDERIO)
        .setPhase(Phase.LATE)
        .addCommonMixins("enderio.MixinRedstoneConduitRebuild", "enderio.MixinDarkSteelNightVisionKeep")),

    FORESTRY(new MixinBuilder("Forestry").addRequiredMod(TargetMod.FORESTRY)
        .setPhase(Phase.LATE)
        .addCommonMixins("forestry.MixinItemInventoryUidFix")),

    GALACTICRAFT(new MixinBuilder("GalactiCraft").addRequiredMod(TargetMod.GALACTICRAFT)
        .setPhase(Phase.LATE)
        .addCommonMixins("galacticraft.MixinGCPlayerHandler")),

    GENDUSTRY(new MixinBuilder("Gendustry").addRequiredMod(TargetMod.GENDUSTRY)
        .setPhase(Phase.LATE)
        .addCommonMixins("gendustry.MixinTileImprinter")),

    GREGTECH_LEGACY_ENERGY(new MixinBuilder("GregTech legacy energy routing").addRequiredMod(TargetMod.GREGTECH)
        .setApplyIf(LateMixins::needsLegacyEnergyPatches)
        .setPhase(Phase.LATE)
        .addCommonMixins(
            "gregtech.AccessorNodeList",
            "gregtech.MixinNodePowerRoutingCache",
            "gregtech.MixinMTECablePowerRouting",
            "gregtech.MixinBaseMetaTileEntityEUIOFaces")),

    GREGTECH_POWER_GOGGLES(new MixinBuilder("GregTech power goggles dimension guard").addRequiredMod(TargetMod.GREGTECH)
        .setPhase(Phase.LATE)
        .addCommonMixins("gregtech.MixinPowerGogglesUtil")),

    HARVESTCRAFT(new MixinBuilder("Pam's HarvestCraft").addRequiredMod(TargetMod.HARVESTCRAFT)
        .setPhase(Phase.LATE)
        .addCommonMixins("harvestcraft.MixinPamFishTrapChunkGuard")),

    HEE(new MixinBuilder("Hardcore Ender Expansion").addRequiredMod(TargetMod.HEE)
        .setPhase(Phase.LATE)
        .addCommonMixins("hee.MixinHEEWorldDataAsyncSave")),

    JABBA(new MixinBuilder("JABBA").addRequiredMod(TargetMod.JABBA)
        .setPhase(Phase.LATE)
        .addCommonMixins("jabba.MixinJabbaDollySpawnerGuard")),

    MATTERMANIPULATOR(new MixinBuilder("MatterManipulator").addRequiredMod(TargetMod.MATTERMANIPULATOR)
        .setPhase(Phase.LATE)
        .addCommonMixins("mattermanipulator.MixinAbstractBuildable")),

    OPENCOMPUTERS_NEI(new MixinBuilder("OpenComputers NEI drag and drop").addRequiredMod(TargetMod.OPENCOMPUTERS)
        .addRequiredMod(TargetMod.NOTENOUGHITEMS)
        .setPhase(Phase.LATE)
        .addClientMixins("opencomputers.MixinNeiGuiHandler")),

    PERSONALSPACE(new MixinBuilder("PersonalSpace").addRequiredMod(TargetMod.PERSONALSPACE)
        .setPhase(Phase.LATE)
        .addCommonMixins(
            "personalspace.MixinPortalTileEntityTeamBinding",
            "personalspace.MixinDimensionConfigRetiredIds",
            "personalspace.MixinPortalTileEntityStaleLink")
        .addClientMixins("personalspace.MixinGuiEditWorldDeleteButton")),

    SERVERUTILITIES(new MixinBuilder("ServerUtilities").addRequiredMod(TargetMod.SERVERUTILITIES)
        .setPhase(Phase.LATE)
        .addCommonMixins(
            "serverutilities.MixinCmdHome",
            "serverutilities.MixinCleanupHub",
            "serverutilities.MixinRanksAccessRecovery",
            "serverutilities.MixinRanksHubTools",
            "serverutilities.MixinCmdVanishSameDimension",
            "serverutilities.MixinCmdSetHome",
            "serverutilities.MixinServerUtilitiesTeamData",
            "serverutilities.MixinUniverseDottedPlayerName",
            "serverutilities.MixinForgeTeamPDimReward",
            "serverutilities.MixinClaimedChunksDisabledRightClick",
            "serverutilities.MixinClaimedChunksHubInteractions",
            "serverutilities.MixinCmdTPACluster",
            "serverutilities.MixinCmdTPAcceptCluster",
            "serverutilities.MixinCmdRTPCurrentWorld",
            "serverutilities.MixinRtpTeleportTask",
            "serverutilities.MixinCmdInvCluster",
            "serverutilities.MixinInvseeContainerTarget",
            "serverutilities.MixinServerUtilitiesPlayerDataNickSync")
        .addClientMixins("serverutilities.MixinMessageUpdateTabName")),

    STRUCTURECOMPAT(
        new MixinBuilder("StructureCompat wireless terminal view cells").addRequiredMod(TargetMod.STRUCTURECOMPAT)
            .addRequiredMod(TargetMod.APPLIEDENERGISTICS2)
            .setPhase(Phase.LATE)
            .addCommonMixins("structurecompat.MixinCompatWctViewCells")),

    THAUMICEXPLORATION(new MixinBuilder("Thaumic Exploration").addRequiredMod(TargetMod.THAUMICEXPLORATION)
        .setPhase(Phase.LATE)
        .addCommonMixins(
            "thaumicexploration.MixinTXBootsEventHandler",
            "thaumicexploration.MixinEverfullUrnChunkGuard")),

    THAUMCRAFT(new MixinBuilder("Thaumcraft").addRequiredMod(TargetMod.THAUMCRAFT)
        .setPhase(Phase.LATE)
        .addCommonMixins(
            "thaumcraft.MixinItemFocusBasic",
            "thaumcraft.MixinItemFocusPortableHole",
            "thaumcraft.MixinItemFocusTrade",
            "thaumcraft.MixinItemFocusWarding",
            "thaumcraft.MixinTileArcaneBoreSleep",
            "thaumcraft.MixinTileArcaneBorePowerCache",
            "thaumcraft.MixinTileInfusionMatrixScan",
            "thaumcraft.MixinEssentiaHandlerSearch")),

    WORLDEDIT(new MixinBuilder("WorldEdit").addRequiredMod(TargetMod.WORLDEDIT)
        .setPhase(Phase.LATE)
        .addCommonMixins("worldedit.MixinForgePlayerHubTools"));

    private final MixinBuilder builder;

    LateMixins(MixinBuilder builder) {
        this.builder = builder;
    }

    private static boolean needsLegacyEnergyPatches() {
        // GT5U 5.09.55.20 added stale-route detection and rebuilds when a machine changes its EU faces.
        ModContainer gregTech = Loader.instance()
            .getIndexedModList()
            .get("gregtech");
        return gregTech != null && gregTech.getProcessedVersion()
            .compareTo(new DefaultArtifactVersion("5.09.55.20")) < 0;
    }

    @Override
    public MixinBuilder getBuilder() {
        return builder;
    }
}
