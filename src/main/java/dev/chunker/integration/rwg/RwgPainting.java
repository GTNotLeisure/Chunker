package dev.chunker.integration.rwg;

import java.util.Arrays;
import java.util.Random;
import java.util.Set;

import net.minecraft.block.Block;
import net.minecraft.init.Blocks;
import net.minecraft.world.biome.BiomeGenBase;

import dev.chunker.integration.RandomSeed;
import dev.chunker.integration.rwg.RwgTerrain.Columns;
import dev.chunker.terrain.TerrainFrame;
import dev.chunker.terrain.TerrainSections;
import rwg2.biomes.realistic.RealisticBiomeBase;
import rwg2.support.RealisticBiomeSupport;
import rwg2.surface.SurfaceBase;
import rwg2.surface.SurfaceCanyon;
import rwg2.surface.SurfaceDesert;
import rwg2.surface.SurfaceDesertMountain;
import rwg2.surface.SurfaceDesertOasis;
import rwg2.surface.SurfaceDuneValley;
import rwg2.surface.SurfaceGrassCanyon;
import rwg2.surface.SurfaceGrassland;
import rwg2.surface.SurfaceGrasslandMix1;
import rwg2.surface.SurfaceGrasslandMixBig;
import rwg2.surface.SurfaceIslandMountainStone;
import rwg2.surface.SurfaceMarshFix;
import rwg2.surface.SurfaceMesa;
import rwg2.surface.SurfaceMountainPolar;
import rwg2.surface.SurfaceMountainSnow;
import rwg2.surface.SurfaceMountainStone;
import rwg2.surface.SurfaceMountainStoneMix1;
import rwg2.surface.SurfacePolar;
import rwg2.surface.SurfaceRedDesert;
import rwg2.surface.SurfaceTundra;
import rwg2.surface.SurfaceVolcanoAsh;
import rwg2.surface.river.SurfaceRiverOasis;
import rwg2.util.CellNoise;
import rwg2.util.NoiseGenerator;

/**
 * A single-owner surface pass for the audited RWG support painters. Neither the live world
 * nor its RNG enters this pass. Commit runs only after Forge has accepted the original input.
 */
public class RwgPainting {

    private static final Set<Class<?>> PAINTERS = Set.of(
        SurfaceBase.class,
        SurfaceCanyon.class,
        SurfaceDesert.class,
        SurfaceDesertMountain.class,
        SurfaceDesertOasis.class,
        SurfaceDuneValley.class,
        SurfaceGrassCanyon.class,
        SurfaceGrassland.class,
        SurfaceGrasslandMix1.class,
        SurfaceGrasslandMixBig.class,
        SurfaceIslandMountainStone.class,
        SurfaceMarshFix.class,
        SurfaceMesa.class,
        SurfaceMountainPolar.class,
        SurfaceMountainSnow.class,
        SurfaceMountainStone.class,
        SurfaceMountainStoneMix1.class,
        SurfacePolar.class,
        SurfaceRedDesert.class,
        SurfaceTundra.class,
        SurfaceVolcanoAsh.class,
        SurfaceRiverOasis.class);
    private static final int COLUMNS = TerrainFrame.COLUMNS;
    private static final byte[] EMPTY = new byte[COLUMNS * 256];

    private final Block[] terrain = new Block[EMPTY.length];
    private final Block[] painted = new Block[EMPTY.length];
    private final TerrainSections sections = new TerrainSections();
    private final byte[] metadata = new byte[EMPTY.length];
    private final BiomeGenBase[] base = new BiomeGenBase[COLUMNS];
    private final BiomeGenBase[] original = new BiomeGenBase[COLUMNS];
    private final BiomeGenBase[] replacements = new BiomeGenBase[COLUMNS];
    private final RealisticBiomeBase[] biomes = new RealisticBiomeBase[COLUMNS];
    private final float[] heights = new float[COLUMNS];
    private final float[] rivers = new float[COLUMNS];
    private final float[] continents = new float[COLUMNS];
    private final Random random = new Random(0L);
    private long before, after;
    private int chunkX, chunkZ;
    private boolean ready;

    // Freeze the dispatch targets on the owner. Unknown painters never execute speculatively.
    protected static SurfaceBase[][] capture(RealisticBiomeBase[] descriptors) {
        var palette = new SurfaceBase[descriptors.length][];
        for (int i = 0; i < descriptors.length; i++) {
            var biome = descriptors[i];
            if (biome == null || biome.getClass() != RealisticBiomeSupport.class || biome.biomeID != i) continue;
            var support = (RealisticBiomeSupport) biome;
            var surfaces = support.surfaces;
            if (surfaces == null || support.surfacesLength != surfaces.length) continue;
            boolean known = true;
            for (var surface : surfaces) {
                if (surface == null || !PAINTERS.contains(surface.getClass())) {
                    known = false;
                    break;
                }
            }
            if (known) palette[i] = surfaces.clone();
        }
        return palette;
    }

    protected void build(int x, int z, Columns columns, NoiseGenerator noise, CellNoise cell, SurfaceBase[][] palette) {
        ready = false;
        for (int i = 0; i < COLUMNS; i++) RwgColumns.fill(terrain, i, columns.heights()[i]);
        for (int i = 0; i < COLUMNS; i++) {
            var biome = columns.biomes()[i];
            if (biome == null || biome.getClass() != RealisticBiomeSupport.class || palette[biome.biomeID] == null)
                return;
            biomes[i] = biome;
            base[i] = original[i] = biome.baseBiome;
            replacements[i] = biome.riverBiome;
        }
        random.setSeed(x * 0x4f9939f508L + z * 0x1ef1565bd5L);
        before = RandomSeed.read(random);
        if (before < 0) return;
        System.arraycopy(columns.heights(), 0, heights, 0, COLUMNS);
        System.arraycopy(columns.rivers(), 0, rivers, 0, COLUMNS);
        System.arraycopy(columns.continents(), 0, continents, 0, COLUMNS);
        System.arraycopy(terrain, 0, painted, 0, terrain.length);
        Arrays.fill(metadata, (byte) 0);
        for (int i = 0; i < COLUMNS; i++) {
            int localX = i & 15, localZ = i >> 4;
            int column = localX * 16 + localZ;
            int bx = x * 16 + localX, bz = z * 16 + localZ;
            var biome = biomes[i];
            float river = -rivers[column];
            if (continents[column] >= 24f && river > 0.05f && river + noise.noise2(bx / 10f, bz / 10f) * 0.15f > 0.8f)
                base[i] = replacements[i];
            for (var surface : palette[biome.biomeID]) {
                surface.paintTerrain(
                    painted,
                    metadata,
                    bx,
                    bz,
                    localZ,
                    localX,
                    -1,
                    null,
                    random,
                    noise,
                    cell,
                    heights,
                    river,
                    base);
            }
            int offset = column << 8;
            painted[offset] = Blocks.bedrock;
            for (int bound = 2; bound <= 5; bound++) painted[offset + random.nextInt(bound)] = Blocks.bedrock;
        }
        chunkX = x;
        chunkZ = z;
        after = RandomSeed.read(random);
        ready = after >= 0;
    }

    protected void copyTerrain(Block[] blocks) {
        System.arraycopy(terrain, 0, blocks, 0, terrain.length);
    }

    protected void pack() {
        sections.prepare(ready ? painted : terrain);
    }

    protected TerrainSections sections() {
        return sections;
    }

    protected void discard() {
        ready = false;
    }

    protected boolean commit(int x, int z, Block[] blocks, byte[] values, BiomeGenBase[] target, Random source,
        Columns columns, SurfaceBase[][] palette) {
        if (!ready || chunkX != x || chunkZ != z) return false;
        ready = false;
        // Array covariance must not leave a partially copied result after advancing the RNG.
        if (blocks.getClass() != Block[].class || target.getClass() != BiomeGenBase[].class
            || blocks.length != terrain.length
            || target.length != COLUMNS
            || !Arrays.equals(values, EMPTY)
            || !Arrays.equals(heights, columns.heights())
            || !Arrays.equals(rivers, columns.rivers())
            || !Arrays.equals(continents, columns.continents())) return false;
        for (int i = 0; i < COLUMNS; i++) {
            var biome = (RealisticBiomeSupport) biomes[i];
            if (biome != columns.biomes()[i] || target[i] != original[i]
                || biome.baseBiome != original[i]
                || biome.riverBiome != replacements[i]) return false;
            var surfaces = palette[biome.biomeID];
            if (biome.surfacesLength != surfaces.length || biome.surfaces == null
                || biome.surfaces.length != surfaces.length) return false;
            for (int j = 0; j < surfaces.length; j++) if (surfaces[j] != biome.surfaces[j]) return false;
        }
        // River carving, map features or event listeners may have changed any cell, including air.
        // Compare identities without dispatching modded equals methods. No writes precede the CAS.
        for (int i = 0; i < terrain.length; i++) if (blocks[i] != terrain[i]) return false;
        if (!RandomSeed.commit(source, before, after)) return false;
        System.arraycopy(painted, 0, blocks, 0, painted.length);
        System.arraycopy(metadata, 0, values, 0, metadata.length);
        System.arraycopy(base, 0, target, 0, base.length);
        return true;
    }
}
