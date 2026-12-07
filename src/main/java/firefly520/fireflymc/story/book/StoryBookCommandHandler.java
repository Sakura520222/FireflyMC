package firefly520.fireflymc.story.book;

import firefly520.fireflymc.FireflyMCMod;
import firefly520.fireflymc.story.progress.StoryAttachments;
import firefly520.fireflymc.story.progress.StoryProgress;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Player-accessible {@code /fireflymc book} command for reclaiming a lost story guidebook.
 *
 * <p>Registered as a sibling of {@code /fireflymc rules} and {@code /fireflymc story} so
 * operator-only {@code /fireflymc story} subcommand permissions and tests remain untouched.</p>
 */
@EventBusSubscriber(modid = FireflyMCMod.MODID)
public final class StoryBookCommandHandler {
    private StoryBookCommandHandler() {}

    @SubscribeEvent
    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("fireflymc")
            .then(Commands.literal("book").executes(context -> {
                ServerPlayer player = context.getSource().getPlayerOrException();
                StoryProgress progress = player.getData(StoryAttachments.PROGRESS.get());
                StoryBookService.ReclaimResult result =
                    StoryBookService.instance().reclaimBook(player, progress);
                return switch (result) {
                    case GRANTED -> {
                        context.getSource().sendSuccess(
                            () -> Component.translatable("story.fireflymc.book.reclaimed")
                                .withStyle(ChatFormatting.GREEN),
                            false
                        );
                        yield 1;
                    }
                    case ALREADY_IN_INVENTORY -> {
                        context.getSource().sendSuccess(
                            () -> Component.translatable("story.fireflymc.book.already_owned")
                                .withStyle(ChatFormatting.AQUA),
                            false
                        );
                        yield 1;
                    }
                    case ON_COOLDOWN -> {
                        context.getSource().sendFailure(
                            Component.translatable("story.fireflymc.book.cooldown"));
                        yield 0;
                    }
                    case SESSION_CLOSED -> {
                        context.getSource().sendFailure(
                            Component.translatable("story.fireflymc.book.session_closed"));
                        yield 0;
                    }
                };
            })));
    }
}
