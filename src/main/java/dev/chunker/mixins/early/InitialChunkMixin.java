package dev.chunker.mixins.early;

import java.util.concurrent.atomic.AtomicBoolean;

import net.minecraft.block.Block;
import net.minecraft.block.BlockStone;
import net.minecraft.init.Blocks;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;

import dev.chunker.integration.SectionStorage;
import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.GeneratedChunk;
import dev.chunker.terrain.InitialSection;

@Mixin(Chunk.class)
public abstract class InitialChunkMixin implements GeneratedChunk {

    @Shadow
    private ExtendedBlockStorage[] storageArrays;
    @Unique
    private boolean chunker$generated;
    @Unique
    private AtomicBoolean chunker$publication;

    @Override
    public AtomicBoolean chunker$publication() {
        return chunker$publication;
    }

    @Override
    public void chunker$publication(AtomicBoolean token) {
        chunker$publication = token;
    }

    @Override
    public boolean chunker$generated() {
        return chunker$generated;
    }

    // Forge keeps both metadata stores, the tile refresh, light handling, dirty flag and notifications.
    @WrapWithCondition(
        method = "func_150807_a",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;func_150818_a(IIILnet/minecraft/block/Block;)V"),
        remap = false,
        require = 0)
    private boolean chunker$featureWrite(ExtendedBlockStorage section, int x, int y, int z, Block block) {
        var chunk = (Chunk) (Object) this;
        var batch = ChunkAccess.populationBatch(chunk.worldObj);
        return batch == null || !batch.writeBlock(chunk, section, x, y, z, block);
    }

    // The delegated constructor has finished. Consume the block buffer once, then leave the
    // original constructor epilogue intact. Other heights and custom chunks use the vanilla loop.
    @ModifyVariable(
        method = "<init>(Lnet/minecraft/world/World;[Lnet/minecraft/block/Block;[BII)V",
        at = @At(value = "STORE", ordinal = 0),
        index = 6,
        require = 0)
    private int chunker$writeColumns(int height, World world, Block[] blocks, byte[] metadata, int chunkX, int chunkZ) {
        if (height != 256 || blocks.length != 65536
            || metadata == null
            || metadata.length != blocks.length
            || storageArrays.length != 16
            || !getClass().equals(Chunk.class)
            || !ChunkAccess.generatingIn(world)
            || Blocks.stone.getClass() != BlockStone.class
            || Block.getBlockById(0) != Blocks.air
            || Block.getBlockById(1) != Blocks.stone
            || Block.getIdFromBlock(Blocks.stone) != 1) return height;
        for (var section : storageArrays) if (section != null) return height;
        boolean sky = !world.provider.hasNoSky;
        var batch = ChunkAccess.populationBatch(world);
        var prepared = batch == null ? null : batch.takeTerrain(chunkX, chunkZ, blocks, metadata);
        if (prepared != null) {
            int result = prepared.install(blocks, metadata, storageArrays, sky);
            if (result >= 0) {
                chunker$generated = result != 0;
                return 0;
            }
        }
        boolean bedrock = Blocks.bedrock.getClass() == Block.class && Block.getBlockById(7) == Blocks.bedrock
            && Block.getIdFromBlock(Blocks.bedrock) == 7;
        boolean water = SectionStorage.stillWater(Blocks.water) && Block.getBlockById(9) == Blocks.water
            && Block.getIdFromBlock(Blocks.water) == 9;
        for (int column = 0; column < 256; column++) {
            int x = column >> 4, z = column & 15;
            int end = (column + 1) << 8;
            for (int i = column << 8; i < end;) {
                var block = blocks[i];
                if (block == null || block == Blocks.air) {
                    // RWG stores long uniform air runs above the surface. Stop at the first
                    // different reference so caves and floating blocks keep constructor order.
                    do {
                        i++;
                    } while (i < end && blocks[i] == block);
                    continue;
                }
                int y = i & 255, layer = y >> 4;
                var section = storageArrays[layer];
                if (section == null) {
                    section = new ExtendedBlockStorage(layer << 4, sky);
                    storageArrays[layer] = section;
                }
                boolean stone = block == Blocks.stone;
                if (stone || bedrock && block == Blocks.bedrock || water && block == Blocks.water) {
                    if (stone) chunker$generated = true;
                    if (section.getClass() == ExtendedBlockStorage.class && section instanceof InitialSection fresh) {
                        int count = stone ? fresh.chunker$placeStoneRun(x, z, blocks, metadata, i)
                            : fresh.chunker$placeBaseRun(x, z, blocks, metadata, i);
                        if (count > 0) {
                            i += count;
                            continue;
                        }
                    }
                }
                section.func_150818_a(x, y & 15, z, block);
                section.setExtBlockMetadata(x, y & 15, z, metadata[i]);
                i++;
            }
        }
        return 0;
    }
}
