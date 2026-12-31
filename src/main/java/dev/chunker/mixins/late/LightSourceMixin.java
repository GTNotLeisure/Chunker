package dev.chunker.mixins.late;

import net.minecraft.block.Block;
import net.minecraft.block.BlockStone;
import net.minecraft.init.Blocks;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import dev.chunker.integration.BuriedLight;
import dev.chunker.integration.ExtendedBlocks;
import dev.chunker.integration.GenerationLighting;
import dev.chunker.integration.LightSources;
import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.GeneratedChunk;
import dev.chunker.terrain.InitialSection;

@Pseudo
@Mixin(targets = "org.embeddedt.archaicfix.lighting.world.lighting.LightingHooks", remap = false)
public abstract class LightSourceMixin {

    @Unique
    private static final ExtendedBlockStorage[] chunker$scanned = new ExtendedBlockStorage[0];

    @Inject(method = "scheduleRelightChecksForColumn", at = @At("HEAD"), cancellable = true, require = 0)
    private static void chunker$queueColumn(World world, EnumSkyBlock type, int x, int z, int min, int max,
        CallbackInfo callback) {
        if (max < 256 && GenerationLighting.queue(world, type, x, z, min, max + 1)) callback.cancel();
    }

    // ArchaicFix still checks the live 3x3 neighborhood and sets both completion flags.
    // Replace only the source walk between those operations on audited generated chunks.
    @ModifyExpressionValue(
        method = "initChunkLighting",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/Chunk;func_76587_i()[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;"),
        require = 0)
    private static ExtendedBlockStorage[] chunker$scan(ExtendedBlockStorage[] sections, Chunk chunk, World world) {
        var batch = ChunkAccess.populationBatch(world);
        if (chunk.getClass() != Chunk.class || !chunk.isChunkLoaded
            || chunk.worldObj != world
            || !(chunk instanceof GeneratedChunk generated)
            || batch == null
            || !BuriedLight.supported()
            || Block.getBlockById(0) != Blocks.air
            || Block.getBlockById(1) != Blocks.stone
            || Blocks.stone.getClass() != BlockStone.class) return sections;

        boolean fresh = generated.chunker$generated();
        var plans = fresh ? LightSources.plans() : LightSources.restoredPlans();
        var plan = plans.take(chunk)
            .orElse(null);
        if (plan == null) plan = plans.take(world, chunk.xPosition, chunk.zPosition)
            .orElse(null);
        if (!fresh && plan == null) return sections;
        int baseX = chunk.xPosition << 4, baseZ = chunk.zPosition << 4;
        boolean current = batch.loadedColumn(baseX, baseZ) == chunk && chunk.getBlockStorageArray() == sections;
        boolean simple = true;
        for (int layer = 0; layer < sections.length; layer++) {
            var section = sections[layer];
            if (section == null) continue;
            var view = section.getClass() == ExtendedBlockStorage.class && section instanceof InitialSection data ? data
                : null;
            int index = 0;
            while (index < 4096) {
                // A callback may change emission, replace the low plane or install a high plane.
                if (current && view != null) {
                    if (plan != null && (index & 63) == 0) index = plan.advance(view, layer, index);
                    if (simple && Blocks.stone.getLightValue() == 0) index = view.chunker$nextSource(index);
                }
                if (index == 4096) break;
                int x = index & 15, z = index >> 4 & 15, y = index >> 8;
                var block = ExtendedBlocks.read(section, x, y, z);
                index++;
                if (block == Blocks.air || current && view != null && chunker$dark(block)) continue;
                int py = (layer << 4) + y;
                if (block.getLightValue(world, baseX + x, py, baseZ + z) > 0)
                    world.updateLightByType(EnumSkyBlock.Block, baseX + x, py, baseZ + z);
                current = batch.loadedColumn(baseX, baseZ) == chunk && chunk.getBlockStorageArray() == sections
                    && sections[layer] == section;
                simple = Block.getBlockById(0) == Blocks.air && Block.getBlockById(1) == Blocks.stone;
            }
        }
        return chunker$scanned;
    }

    // Forge's default positional method reads the same cell again, then delegates to getLightValue.
    // Restrict this shortcut to exact vanilla classes on the currently installed section.
    @Unique
    private static boolean chunker$dark(Block block) {
        return LightSources.dark(block);
    }
}
