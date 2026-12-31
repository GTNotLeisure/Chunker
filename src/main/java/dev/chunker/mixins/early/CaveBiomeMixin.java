package dev.chunker.mixins.early;

import net.minecraft.block.Block;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.gen.MapGenCaves;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;

import dev.chunker.terrain.CavePath;
import dev.chunker.terrain.MapCandidates;

@Mixin(MapGenCaves.class)
public abstract class CaveBiomeMixin implements MapCandidates.Cave, CavePath.Carver {

    @Shadow(remap = false)
    protected abstract boolean isOceanBlock(Block[] data, int index, int x, int y, int z, int chunkX, int chunkZ);

    @Shadow(remap = false)
    protected abstract boolean isTopBlock(Block[] data, int index, int x, int y, int z, int chunkX, int chunkZ);

    @Shadow(remap = false)
    protected abstract void digBlock(Block[] data, int index, int x, int y, int z, int chunkX, int chunkZ,
        boolean foundTop);

    @Unique
    private CavePath.Cursor chunker$paths;

    @Override
    public CavePath.Cursor chunker$exchangePaths(CavePath.Cursor paths) {
        var previous = chunker$paths;
        chunker$paths = paths;
        return previous;
    }

    @Override
    public boolean chunker$ocean(Block[] data, int index, int x, int y, int z, int chunkX, int chunkZ) {
        return isOceanBlock(data, index, x, y, z, chunkX, chunkZ);
    }

    @Override
    public boolean chunker$dig(Block[] data, int index, int x, int y, int z, int chunkX, int chunkZ, boolean top) {
        boolean foundTop = isTopBlock(data, index, x, y, z, chunkX, chunkZ) || top;
        digBlock(data, index, x, y, z, chunkX, chunkZ, foundTop);
        return foundTop;
    }

    // Capture the native cursor before each bounding box. A missing hook invalidates the
    // path at the first unmatched ocean query. No world or block data enters the worker.
    @Inject(
        method = "func_151541_a",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/util/MathHelper;floor_double(D)I",
            ordinal = 0,
            remap = true),
        remap = false,
        require = 0)
    private void chunker$trace(long seed, int x, int z, Block[] blocks, double px, double py, double pz, float radius,
        float yaw, float pitch, int step, int length, double vertical, CallbackInfo callback) {
        if ((Object) this instanceof MapCandidates.Probe probe) probe.trace(px, py, pz, radius, step, length, vertical);
    }

    // Only the root call in the origin loop can be consumed. Rooms and fallbacks recurse natively.
    @WrapWithCondition(
        method = "func_151538_a",
        remap = false,
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/gen/MapGenCaves;func_151541_a(JII[Lnet/minecraft/block/Block;DDDFFFIID)V"),
        require = 0)
    private boolean chunker$tunnel(MapGenCaves generator, long seed, int x, int z, Block[] blocks, double px, double py,
        double pz, float radius, float yaw, float pitch, int step, int length, double vertical) {
        return chunker$paths == null || generator != (Object) this || !chunker$paths.carve(this, seed, x, z, blocks);
    }

    @Unique
    private BiomeGenBase[] chunker$biomes;

    @Override
    public BiomeGenBase[] chunker$exchangeBiomes(BiomeGenBase[] columns) {
        var previous = chunker$biomes;
        chunker$biomes = columns;
        return previous;
    }

    // Forge checks the top block and digs it separately. Both calls ask for the same biome at
    // every Y in the column. RWG resolves markers here that need not match the painted biome.
    @Redirect(
        method = { "isTopBlock", "digBlock" },
        remap = false,
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/World;getBiomeGenForCoords(II)Lnet/minecraft/world/biome/BiomeGenBase;",
            remap = true),
        require = 0)
    private BiomeGenBase chunker$biome(World world, int x, int z) {
        // A transformed tunnel must never escape the detached ocean probe into a world read.
        if ((Object) this instanceof MapCandidates.Probe)
            throw new IllegalStateException("Biome query in detached cave probe");
        var columns = chunker$biomes;
        if (columns == null) return world.getBiomeGenForCoords(x, z);
        int index = (x & 15) | (z & 15) << 4;
        var biome = columns[index];
        if (biome == null) columns[index] = biome = world.getBiomeGenForCoords(x, z);
        return biome;
    }
}
