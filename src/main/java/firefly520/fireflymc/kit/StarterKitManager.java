package firefly520.fireflymc.kit;

import com.mojang.serialization.Codec;
import firefly520.fireflymc.FireflyMCMod;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.List;

public final class StarterKitManager {
    private final AttachmentType<Boolean> claimed = AttachmentRegistry.create(
            Identifier.fromNamespaceAndPath(FireflyMCMod.MODID, "starter_kit_claimed"),
            builder -> builder.persistent(Codec.BOOL).copyOnDeath());

    public void giveStarterKit(ServerPlayer player) {
        if (Boolean.TRUE.equals(player.getAttached(claimed))) {
            player.sendSystemMessage(Component.translatable("fireflymc.starter_kit.welcome"));
            return;
        }

        // The UUID's player save stores the claim beside the inventory. Death copies the claim to the new player.
        player.setAttached(claimed, true);
        boolean overflow = false;
        for (ItemStack stack : createStarterItems()) {
            player.getInventory().add(stack);
            if (!stack.isEmpty()) {
                player.spawnAtLocation(player.level(), stack);
                overflow = true;
            }
        }
        if (overflow) {
            player.sendSystemMessage(Component.translatable("fireflymc.starter_kit.overflow")
                    .withStyle(ChatFormatting.RED));
        }
        player.sendSystemMessage(Component.translatable("fireflymc.starter_kit.received")
                .withStyle(ChatFormatting.GREEN));
        FireflyMCMod.LOGGER.info("Granted the FireflyMC starter kit");
    }

    private static List<ItemStack> createStarterItems() {
        return List.of(new ItemStack(Items.STONE_SWORD), new ItemStack(Items.STONE_PICKAXE),
                new ItemStack(Items.STONE_AXE), new ItemStack(Items.STONE_SHOVEL),
                new ItemStack(Items.BREAD, 32), new ItemStack(Items.TORCH, 64), new ItemStack(Items.OAK_PLANKS, 64),
                new ItemStack(Items.BED.red()), new ItemStack(Items.CHEST));
    }
}
