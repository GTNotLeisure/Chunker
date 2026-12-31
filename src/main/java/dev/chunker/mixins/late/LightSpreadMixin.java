package dev.chunker.mixins.late;

import net.minecraft.block.Block;
import net.minecraft.block.BlockAir;
import net.minecraft.block.BlockDirt;
import net.minecraft.block.BlockGrass;
import net.minecraft.block.BlockGravel;
import net.minecraft.block.BlockSand;
import net.minecraft.block.BlockStaticLiquid;
import net.minecraft.block.BlockStone;
import net.minecraft.init.Blocks;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraft.world.gen.ChunkProviderServer;

import org.embeddedt.archaicfix.lighting.collections.PooledLongQueue;
import org.embeddedt.archaicfix.lighting.world.lighting.BlockPos;
import org.embeddedt.archaicfix.lighting.world.lighting.BlockPos.MutableBlockPos;
import org.embeddedt.archaicfix.lighting.world.lighting.LightingEngine;
import org.embeddedt.archaicfix.lighting.world.lighting.LightingEngineHelpers;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.llamalad7.mixinextras.sugar.Local;

import dev.chunker.integration.ExtendedBlocks;
import dev.chunker.integration.LightStencil;
import dev.chunker.integration.SectionStorage;
import dev.chunker.server.ChunkAccess;

@Mixin(value = LightingEngine.class, remap = false)
public abstract class LightSpreadMixin {

    @Shadow
    @Final
    private static long[] neighborShifts;
    @Shadow
    @Final
    private World world;
    @Shadow
    @Final
    private MutableBlockPos curPos;
    @Shadow
    @Final
    private PooledLongQueue initialBrightenings;
    @Shadow
    @Final
    private PooledLongQueue initialDarkenings;
    @Shadow
    private long curData;
    @Shadow
    private Chunk curChunk;
    @Shadow
    private boolean isNeighborDataValid;
    @Unique
    private MutableBlockPos chunker$neighbor;

    @Shadow
    protected abstract void spreadLightFromCursor(int level, EnumSkyBlock type);

    @Shadow
    protected abstract int getPosOpacity(BlockPos position, Block state);

    @Shadow
    protected abstract void enqueueBrightening(BlockPos position, long key, int level, Chunk chunk, EnumSkyBlock type);

    @Shadow
    protected abstract void enqueueDarkening(BlockPos position, long key, int level, Chunk chunk, EnumSkyBlock type);

    @Shadow
    protected abstract void enqueueBrighteningFromCursor(int level, EnumSkyBlock type);

    @Shadow
    protected abstract boolean nextItem();

    // These audited types inherit both opacity methods from Block. Other subclasses may
    // inspect the world or mutate it, even when the light level cannot change.
    @Unique
    private static boolean chunker$plainOpacity(Block block) {
        return block == Blocks.air && block.getClass() == BlockAir.class
            || block == Blocks.stone && block.getClass() == BlockStone.class
            || block == Blocks.dirt && block.getClass() == BlockDirt.class
            || block == Blocks.grass && block.getClass() == BlockGrass.class
            || SectionStorage.stillWater(block)
            || block == Blocks.lava && block.getClass() == BlockStaticLiquid.class
            || block == Blocks.sand && block.getClass() == BlockSand.class
            || block == Blocks.gravel && block.getClass() == BlockGravel.class
            || block == Blocks.bedrock && block.getClass() == Block.class;
    }

    @Unique
    private static int chunker$attenuation(Block block) {
        return Math.max(1, Math.min(15, block.getLightOpacity()));
    }

    @Redirect(
        method = "getChunk",
        at = @At(
            value = "INVOKE",
            target = "Lorg/embeddedt/archaicfix/lighting/world/lighting/LightingEngineHelpers;getLoadedChunk(Lnet/minecraft/world/chunk/IChunkProvider;II)Lnet/minecraft/world/chunk/Chunk;"),
        require = 0)
    private Chunk chunker$loadedNeighbor(IChunkProvider provider, int x, int z) {
        var batch = ChunkAccess.populationBatch(world);
        if (batch != null && provider.getClass() == ChunkProviderServer.class
            && world instanceof WorldServer server
            && provider == server.theChunkProviderServer) {
            var chunk = batch.loadedColumn(x << 4, z << 4);
            if (chunk != null) return chunk;
        }
        return LightingEngineHelpers.getLoadedChunk(provider, x, z);
    }

    // ArchaicFix performs no writes in the first pass. Classify consecutive sky requests
    // directly into its two initial queues and leave the application barriers untouched.
    @Redirect(
        method = "processLightUpdatesForTypeInner",
        at = @At(
            value = "INVOKE",
            target = "Lorg/embeddedt/archaicfix/lighting/world/lighting/LightingEngine;nextItem()Z",
            ordinal = 0),
        require = 0)
    private boolean chunker$skyQueue(LightingEngine engine, @Local(argsOnly = true) EnumSkyBlock type) {
        if (type != EnumSkyBlock.Sky || !ChunkAccess.generatingIn(world) || world.provider.hasNoSky) return nextItem();
        while (nextItem()) {
            if (curChunk == null) continue;
            if (curChunk.getClass() != Chunk.class || curChunk.worldObj != world) return true;
            int x = curPos.getX() & 15, y = curPos.getY(), z = curPos.getZ() & 15;
            var section = curChunk.getBlockStorageArray()[y >> 4];
            boolean exposed = curChunk.canBlockSeeTheSky(x, y, z);
            if (section == null) {
                if (exposed) continue;
                return true;
            }
            if (section.getClass() != ExtendedBlockStorage.class) return true;
            var light = section.getSkylightArray();
            if (!LightStencil.supported(light)) return true;
            int localY = y & 15;
            int old = light.get(x, localY, z);
            int value = 15;
            if (!exposed) {
                var block = ExtendedBlocks.read(section, x, localY, z);
                if (!chunker$plainOpacity(block)) return true;
                int opacity = chunker$attenuation(block);
                if (opacity >= 15) value = 0;
                else if (x == 0 || x == 15 || localY == 0 || localY == 15 || z == 0 || z == 15) return true;
                else {
                    int neighbors = LightStencil.neighbors(light, x, localY, z, 1);
                    value = Math.max(0, LightStencil.maximum(neighbors) - opacity);
                }
            }
            if (old < value) initialBrightenings.add((long) value << 60 | curData);
            else if (old > value) initialDarkenings.add(curData);
        }
        return false;
    }

    // A brightening pass is the last operation on this cursor. The next item invalidates
    // its neighbor records. Within one column all six records share the same chunk.
    @Redirect(
        method = "processLightUpdatesForTypeInner",
        at = @At(
            value = "INVOKE",
            target = "Lorg/embeddedt/archaicfix/lighting/world/lighting/LightingEngine;spreadLightFromCursor(ILnet/minecraft/world/EnumSkyBlock;)V"),
        require = 0)
    private void chunker$spread(LightingEngine engine, int level, EnumSkyBlock type) {
        int x = curPos.getX() & 15, y = curPos.getY() & 15, z = curPos.getZ() & 15;
        if (x == 0 || x == 15
            || z == 0
            || z == 15
            || isNeighborDataValid
            || curChunk.getClass() != Chunk.class
            || !ChunkAccess.generatingIn(world)) {
            spreadLightFromCursor(level, type);
            return;
        }
        var section = curChunk.getBlockStorageArray()[curPos.getY() >> 4];
        if (section == null || y == 0 || y == 15) {
            chunker$seam(level, type, section, x, z);
            return;
        }
        if (section.getClass() != ExtendedBlockStorage.class || type == EnumSkyBlock.Sky && world.provider.hasNoSky) {
            spreadLightFromCursor(level, type);
            return;
        }
        var light = type == EnumSkyBlock.Sky ? section.getSkylightArray() : section.getBlocklightArray();
        if (!LightStencil.supported(light)) {
            spreadLightFromCursor(level, type);
            return;
        }
        // Snapshot light before the first callback. Read each block only when its turn arrives.
        // Legacy EnumFacing.WEST has a positive X offset. Match the engine's actual key order.
        int west = neighborShifts[4] > 0 ? 1 : -1;
        int neighbors = LightStencil.neighbors(light, x, y, z, west);
        chunker$apply(level, type, neighbors, west, section, section, section);
    }

    // The fourth iterator drains exactly one darkening level. Consume consecutive interior
    // cells here and hand the first unsupported cursor back to the original loop unchanged.
    @Redirect(
        method = "processLightUpdatesForTypeInner",
        at = @At(
            value = "INVOKE",
            target = "Lorg/embeddedt/archaicfix/lighting/world/lighting/LightingEngine;nextItem()Z",
            ordinal = 3),
        require = 0)
    private boolean chunker$darkQueue(LightingEngine engine, @Local(argsOnly = true) EnumSkyBlock type,
        @Local(index = 3) int level) {
        if (type != EnumSkyBlock.Sky || !ChunkAccess.generatingIn(world) || world.provider.hasNoSky) return nextItem();
        while (nextItem()) {
            if (!chunker$darken(level)) return true;
        }
        return false;
    }

    @Unique
    private boolean chunker$darken(int level) {
        int x = curPos.getX() & 15, y = curPos.getY() & 15, z = curPos.getZ() & 15;
        if (x == 0 || x == 15
            || y == 0
            || y == 15
            || z == 0
            || z == 15
            || curChunk == null
            || curChunk.getClass() != Chunk.class
            || curChunk.worldObj != world) return false;
        var section = curChunk.getBlockStorageArray()[curPos.getY() >> 4];
        if (section == null || section.getClass() != ExtendedBlockStorage.class) return false;
        var light = section.getSkylightArray();
        if (!LightStencil.supported(light)) return false;
        if (light.get(x, y, z) >= level) return true;
        if (curChunk.canBlockSeeTheSky(x, curPos.getY(), z)) {
            enqueueBrighteningFromCursor(level, EnumSkyBlock.Sky);
            return true;
        }
        var block = ExtendedBlocks.read(section, x, y, z);
        if (!chunker$plainOpacity(block)) return false;
        int opacity = chunker$attenuation(block);
        int west = neighborShifts[4] > 0 ? 1 : -1;
        int neighbors = LightStencil.neighbors(light, x, y, z, west);
        if (LightStencil.maximum(neighbors) - opacity >= level) {
            enqueueBrighteningFromCursor(level, EnumSkyBlock.Sky);
            return true;
        }
        // Neighbor light is sampled once, but each block and its contextual opacity are
        // resolved in the original order. A previous callback may have changed that block.
        if (chunker$neighbor == null) chunker$neighbor = new MutableBlockPos();
        int next = 0;
        for (int side = 0; neighbors != 0; side++, neighbors >>>= 4) {
            int old = neighbors & 15;
            if (old == 0) continue;
            int px = curPos.getX() + (side == 4 ? west : side == 5 ? -west : 0);
            int py = curPos.getY() + (side == 0 ? -1 : side == 1 ? 1 : 0);
            int pz = curPos.getZ() + (side == 2 ? -1 : side == 3 ? 1 : 0);
            var state = ExtendedBlocks.read(section, px & 15, py & 15, pz & 15);
            boolean darken;
            if (chunker$plainOpacity(state)) {
                darken = level > old && level - chunker$attenuation(state) >= old;
                if (darken) chunker$neighbor.setPos(px, py, pz);
            } else darken = level - getPosOpacity(chunker$neighbor.setPos(px, py, pz), state) >= old;
            if (darken)
                enqueueDarkening(chunker$neighbor, curData + neighborShifts[side], old, curChunk, EnumSkyBlock.Sky);
            else next = Math.max(next, old - opacity);
        }
        enqueueBrighteningFromCursor(next, EnumSkyBlock.Sky);
        return true;
    }

    // Cross only vertical seams. Retain the exact references that the engine would have
    // fetched, even if an earlier enqueue allocates a previously absent section.
    @Unique
    private void chunker$seam(int level, EnumSkyBlock type, ExtendedBlockStorage middle, int x, int z) {
        int y = curPos.getY();
        if (y <= 0 || y >= 255) {
            spreadLightFromCursor(level, type);
            return;
        }
        var storage = curChunk.getBlockStorageArray();
        var down = storage[(y - 1) >> 4];
        var up = storage[(y + 1) >> 4];
        if (middle != null && middle.getClass() != ExtendedBlockStorage.class
            || down != null && down.getClass() != ExtendedBlockStorage.class
            || up != null && up.getClass() != ExtendedBlockStorage.class) {
            spreadLightFromCursor(level, type);
            return;
        }
        int west = neighborShifts[4] > 0 ? 1 : -1;
        boolean sky = type == EnumSkyBlock.Sky;
        int neighbors = chunker$cached(down, x, y - 1, z, sky) | chunker$cached(up, x, y + 1, z, sky) << 4
            | chunker$cached(middle, x, y, z - 1, sky) << 8
            | chunker$cached(middle, x, y, z + 1, sky) << 12
            | chunker$cached(middle, x + west, y, z, sky) << 16
            | chunker$cached(middle, x - west, y, z, sky) << 20;
        chunker$apply(level, type, neighbors, west, middle, down, up);
    }

    @Unique
    private int chunker$cached(ExtendedBlockStorage storage, int x, int y, int z, boolean sky) {
        if (storage == null) return sky && curChunk.canBlockSeeTheSky(x, y, z) ? 15 : 0;
        if (!sky) return storage.getExtBlocklightValue(x, y & 15, z);
        return curChunk.worldObj.provider.hasNoSky ? 0 : storage.getExtSkylightValue(x, y & 15, z);
    }

    @Unique
    private void chunker$apply(int level, EnumSkyBlock type, int neighbors, int west, ExtendedBlockStorage middle,
        ExtendedBlockStorage down, ExtendedBlockStorage up) {
        int x = curPos.getX(), y = curPos.getY(), z = curPos.getZ();
        if (chunker$neighbor == null) chunker$neighbor = new MutableBlockPos();
        chunker$brighten(down, x, y - 1, z, 0, level, neighbors & 15, type);
        chunker$brighten(up, x, y + 1, z, 1, level, neighbors >> 4 & 15, type);
        chunker$brighten(middle, x, y, z - 1, 2, level, neighbors >> 8 & 15, type);
        chunker$brighten(middle, x, y, z + 1, 3, level, neighbors >> 12 & 15, type);
        chunker$brighten(middle, x + west, y, z, 4, level, neighbors >> 16 & 15, type);
        chunker$brighten(middle, x - west, y, z, 5, level, neighbors >> 20 & 15, type);
    }

    @Unique
    private void chunker$brighten(ExtendedBlockStorage section, int x, int y, int z, int side, int level, int previous,
        EnumSkyBlock type) {
        var block = section == null ? Blocks.air : ExtendedBlocks.read(section, x & 15, y & 15, z & 15);
        int value;
        if (chunker$plainOpacity(block)) {
            // Only the audited default methods are side-effect free. Opacity is at least one.
            if (level <= previous + 1) return;
            value = level - chunker$attenuation(block);
            if (value <= previous) return;
            chunker$neighbor.setPos(x, y, z);
        } else {
            value = level - getPosOpacity(chunker$neighbor.setPos(x, y, z), block);
            if (value <= previous) return;
        }
        enqueueBrightening(chunker$neighbor, curData + neighborShifts[side], value, curChunk, type);
    }
}
