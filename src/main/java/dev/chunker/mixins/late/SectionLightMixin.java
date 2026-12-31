package dev.chunker.mixins.late;

import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.WorldServer;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.NibbleArray;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

import dev.chunker.server.ChunkAccess;
import dev.chunker.server.ChunkAccess.Batch;
import dev.chunker.terrain.InitialSection;

@Pseudo
@Mixin(targets = "org.embeddedt.archaicfix.lighting.world.lighting.LightingEngine", remap = false)
public abstract class SectionLightMixin {

    @Shadow
    private long curData;
    @Shadow
    private Chunk curChunk;

    @Shadow
    protected abstract int calculateNewLightFromCursor(int emission, int opacity, EnumSkyBlock type);

    @Shadow
    protected abstract int calculateNewLightFromCursor(EnumSkyBlock type);

    // The initial queue always reads the cached light first. For an exposed sky cell the engine's
    // source is already maximal, so neither the block nor its opacity contributes to the result.
    @Redirect(
        method = "processLightUpdatesForTypeInner",
        at = @At(
            value = "INVOKE",
            target = "Lorg/embeddedt/archaicfix/lighting/world/lighting/LightingEngine;calculateNewLightFromCursor(Lnet/minecraft/world/EnumSkyBlock;)I"),
        require = 0)
    private int chunker$sourceLight(@Coerce Object engine, EnumSkyBlock type) {
        if (type == EnumSkyBlock.Sky && curChunk.getClass() == Chunk.class
            && ChunkAccess.generatingIn(curChunk.worldObj)) {
            int y = (int) (curData >>> 52) & 255;
            if (curChunk.canBlockSeeTheSky((int) (curData >>> 26) & 15, y, (int) curData & 15)) {
                var section = curChunk.getBlockStorageArray()[y >> 4];
                if (section == null
                    || section.getClass() == ExtendedBlockStorage.class && section instanceof InitialSection view
                        && view.chunker$byteIdsOnly())
                    return EnumSkyBlock.Sky.defaultLightValue;
            }
        }
        return calculateNewLightFromCursor(type);
    }

    // Both comparisons use the exact same six-neighbor maximum. When the cell actually
    // darkens, ArchaicFix fetches its full records before the first neighbor callback.
    @Redirect(
        method = { "calculateNewLightFromCursor(Lnet/minecraft/world/EnumSkyBlock;)I",
            "processLightUpdatesForTypeInner" },
        at = @At(
            value = "INVOKE",
            target = "Lorg/embeddedt/archaicfix/lighting/world/lighting/LightingEngine;calculateNewLightFromCursor(IILnet/minecraft/world/EnumSkyBlock;)I"),
        require = 0)
    private int chunker$initialLight(@Coerce Object engine, int emission, int opacity, EnumSkyBlock type) {
        if (emission >= 15 - opacity) return emission;

        // ArchaicFix 0.8.2 packs Z, X and Y in 26, 26 and 8 bits. The horizontal bias is a multiple of 16.
        int x = (int) (curData >>> 26) & 15;
        int z = (int) curData & 15;
        int y = (int) (curData >>> 52) & 255;
        int localY = y & 15;
        if (curChunk.getClass() != Chunk.class || !ChunkAccess.generatingIn(curChunk.worldObj))
            return calculateNewLightFromCursor(emission, opacity, type);

        boolean sky = type == EnumSkyBlock.Sky;
        if (x == 0 || x == 15 || z == 0 || z == 15) {
            var batch = ChunkAccess.populationBatch(curChunk.worldObj);
            if (batch != null && curChunk.worldObj instanceof WorldServer server
                && server.getChunkProvider() == server.theChunkProviderServer) {
                int maximum = chunker$edgeMaximum(batch, x, y, z, sky);
                if (maximum >= 0) return Math.max(emission, maximum - opacity);
            }
            return calculateNewLightFromCursor(emission, opacity, type);
        }
        var section = curChunk.getBlockStorageArray()[y >> 4];
        if (section == null || localY == 0 || localY == 15) {
            int vertical = Math.max(chunker$light(x, y + 1, z, sky), chunker$light(x, y - 1, z, sky));
            int eastWest = Math.max(chunker$light(x + 1, y, z, sky), chunker$light(x - 1, y, z, sky));
            int northSouth = Math.max(chunker$light(x, y, z + 1, sky), chunker$light(x, y, z - 1, sky));
            return Math.max(emission, Math.max(vertical, Math.max(eastWest, northSouth)) - opacity);
        }
        if (section.getClass() != ExtendedBlockStorage.class)
            return calculateNewLightFromCursor(emission, opacity, type);
        if (sky && curChunk.worldObj.provider.hasNoSky) return emission;
        var light = sky ? section.getSkylightArray() : section.getBlocklightArray();
        if (light == null || light.getClass() != NibbleArray.class)
            return calculateNewLightFromCursor(emission, opacity, type);
        int above = light.get(x, localY + 1, z);
        if (above == 15) return 15 - opacity;
        int vertical = Math.max(above, light.get(x, localY - 1, z));
        int eastWest = Math.max(light.get(x + 1, localY, z), light.get(x - 1, localY, z));
        int northSouth = Math.max(light.get(x, localY, z + 1), light.get(x, localY, z - 1));
        return Math.max(emission, Math.max(vertical, Math.max(eastWest, northSouth)) - opacity);
    }

    // Cross at most one boundary per horizontal axis. Never load a chunk to complete a light read.
    // Resolve both neighbors before reading light so a miss can return to the original queue unchanged.
    @Unique
    private int chunker$edgeMaximum(Batch batch, int x, int y, int z, boolean sky) {
        int px = (curChunk.xPosition << 4) + x;
        int pz = (curChunk.zPosition << 4) + z;
        if (batch.loadedColumn(px, pz) != curChunk) return -1;
        var acrossX = x == 0 ? batch.loadedColumn(px - 1, pz) : x == 15 ? batch.loadedColumn(px + 1, pz) : curChunk;
        var acrossZ = z == 0 ? batch.loadedColumn(px, pz - 1) : z == 15 ? batch.loadedColumn(px, pz + 1) : curChunk;
        if (acrossX == null || acrossZ == null
            || !chunker$standard(curChunk, y, sky)
            || acrossX != curChunk && !chunker$standard(acrossX, y, sky)
            || acrossZ != curChunk && !chunker$standard(acrossZ, y, sky)
            || (y & 15) == 0 && y > 0 && !chunker$standard(curChunk, y - 1, sky)
            || (y & 15) == 15 && y < 255 && !chunker$standard(curChunk, y + 1, sky)) return -1;
        int vertical = Math.max(chunker$light(x, y - 1, z, sky), chunker$light(x, y + 1, z, sky));
        int north = chunker$sample(z == 0 ? acrossZ : curChunk, x, y, (z - 1) & 15, sky);
        int south = chunker$sample(z == 15 ? acrossZ : curChunk, x, y, (z + 1) & 15, sky);
        int west = chunker$sample(x == 0 ? acrossX : curChunk, (x - 1) & 15, y, z, sky);
        int east = chunker$sample(x == 15 ? acrossX : curChunk, (x + 1) & 15, y, z, sky);
        return Math.max(vertical, Math.max(Math.max(north, south), Math.max(west, east)));
    }

    @Unique
    private static boolean chunker$standard(Chunk chunk, int y, boolean sky) {
        var sections = chunk.getBlockStorageArray();
        if (sections.length != 16) return false;
        var section = sections[y >> 4];
        if (section == null) return true;
        if (section.getClass() != ExtendedBlockStorage.class) return false;
        var light = sky ? section.getSkylightArray() : section.getBlocklightArray();
        return light != null && light.getClass() == NibbleArray.class;
    }

    // Missing sections use the column height, even when the adjacent section has a light array.
    @Unique
    private int chunker$light(int x, int y, int z, boolean sky) {
        return chunker$sample(curChunk, x, y, z, sky);
    }

    @Unique
    private static int chunker$sample(Chunk chunk, int x, int y, int z, boolean sky) {
        if ((y & ~255) != 0) return 0;
        var section = chunk.getBlockStorageArray()[y >> 4];
        if (section == null) return sky && chunk.canBlockSeeTheSky(x, y, z) ? 15 : 0;
        if (!sky) return section.getExtBlocklightValue(x, y & 15, z);
        return chunk.worldObj.provider.hasNoSky ? 0 : section.getExtSkylightValue(x, y & 15, z);
    }
}
