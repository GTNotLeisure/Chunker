package dev.chunker.mixins.early;

import java.util.Random;

import net.minecraft.block.Block;
import net.minecraft.world.World;
import net.minecraft.world.WorldProviderSurface;
import net.minecraft.world.WorldServer;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.gen.MapGenBase;
import net.minecraft.world.gen.MapGenCaves;
import net.minecraft.world.gen.structure.MapGenMineshaft;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

import cpw.mods.fml.common.Loader;
import dev.chunker.integration.Mods;
import dev.chunker.server.ChunkAccess;
import dev.chunker.terrain.CavePath;
import dev.chunker.terrain.MapCandidates;
import dev.chunker.terrain.TerrainFrame;

@Mixin(MapGenBase.class)
public abstract class MapOriginsMixin {

    @Shadow
    protected Random rand;

    @Shadow(remap = false)
    protected abstract void func_151538_a(World world, int originX, int originZ, int x, int z, Block[] blocks);

    @Unique
    private static boolean chunker$surface(World world) {
        // BOP changes spawn suitability and inherits the overworld biome lookup unchanged.
        var type = world.provider.getClass();
        return type == WorldProviderSurface.class || type.getName()
            .equals("biomesoplenty.common.world.WorldProviderSurfaceBOP");
    }

    @Unique
    private boolean chunker$standardMine() {
        if (!((Object) this instanceof MapCandidates.Mineshaft mine) || mine.chunker$chance() != 0.004D) return false;
        if (getClass().equals(MapGenMineshaft.class)) return true;
        // This version changes only the structure start, not the spawn predicate.
        if (!getClass().getName()
            .equals("ganymedes01.etfuturum.world.structure.MapGenMesaMineshaft")) return false;
        var mod = Loader.instance()
            .getIndexedModList()
            .get(Mods.ET_FUTURUM.getID());
        return mod != null && "2.6.66-GTNH".equals(mod.getVersion());
    }

    @Inject(
        method = "func_151539_a",
        at = @At(value = "INVOKE_ASSIGN", target = "Ljava/util/Random;nextLong()J", ordinal = 1, remap = false),
        locals = LocalCapture.CAPTURE_FAILSOFT,
        cancellable = true,
        require = 0,
        remap = false)
    private void chunker$origins(IChunkProvider provider, World world, int x, int z, Block[] blocks,
        CallbackInfo callback, int range, long scaleX, long scaleZ) {
        if (range != MapCandidates.RANGE || blocks == null
            || !(provider instanceof MapCandidates.Source source)
            || !ChunkAccess.generatingIn(world)) return;
        boolean cave = getClass().equals(MapGenCaves.class);
        if (!cave && !chunker$standardMine()) return;
        var plan = source.chunker$candidates(x, z);
        long seed = world.getSeed();
        if (plan == null || !plan.matches(rand, seed, scaleX, scaleZ)) return;
        var cache = cave && (Object) this instanceof MapCandidates.Cave columns
            && world.getClass() == WorldServer.class
            && chunker$surface(world) ? columns : null;
        var paths = cache == null ? null : new CavePath.Cursor();
        var previousPaths = cache == null ? null : cache.chunker$exchangePaths(paths);
        var previous = cache == null ? null : cache.chunker$exchangeBiomes(new BiomeGenBase[TerrainFrame.COLUMNS]);
        try {
            for (int i = plan.next(cave, 0); i >= 0; i = plan.next(cave, i + 1)) {
                int ax = x - range + i / MapCandidates.WIDTH, az = z - range + i % MapCandidates.WIDTH;
                if (paths != null) paths.select(plan.path(i));
                rand.setSeed(ax * scaleX ^ az * scaleZ ^ seed);
                func_151538_a(world, ax, az, x, z, blocks);
            }
        } finally {
            if (cache != null) {
                cache.chunker$exchangeBiomes(previous);
                cache.chunker$exchangePaths(previousPaths);
            }
        }
        callback.cancel();
    }
}
