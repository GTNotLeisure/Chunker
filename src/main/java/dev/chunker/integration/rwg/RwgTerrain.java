package dev.chunker.integration.rwg;

import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Executor;

import net.minecraft.block.Block;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;

import dev.chunker.area.ChunkPos;
import dev.chunker.integration.rwg.RwgLandforms.Geometry;
import dev.chunker.terrain.MapCandidates;
import dev.chunker.terrain.MapPlanning;
import dev.chunker.terrain.TerrainPipeline;
import dev.chunker.terrain.TerrainSections;
import rwg2.biomes.realistic.RealisticBiomeBase;
import rwg2.config.ClimateBandConfig;
import rwg2.config.MigrationConfig;
import rwg2.support.RealisticBiomeSupport;
import rwg2.surface.SurfaceBase;
import rwg2.terrain.TerrainBase;
import rwg2.util.CellNoise;
import rwg2.util.NoiseGenerator;
import rwg2.world.ChunkGeneratorRealistic;
import rwg2.world.ChunkManagerRealistic;

/**
 * A window of independent, world-free RWG samplers per live manager. Only the owner can submit a new pass or consume
 * completed output. Generation never waits for the worker, even when a decorator loads the next chunk early.
 */
public class RwgTerrain {

    public interface Source {

        RwgTerrain chunker$terrain();
    }

    public interface Output {

        Columns chunker$columns();
    }

    // These are the dense outputs used by carving, map generation and surface replacement. Interpolation
    // scratch buffers stay with the sampler. The live generator keeps all of its original array identities.
    public record Columns(RealisticBiomeBase[] biomes, float[] heights, float[] beds, float[] mountains, float[] hosts,
        float[] rivers, float[] continents, byte[] volcanoes, float[] mapBiomes, int[] grid, float[] riverSample) {

        private void copyTo(Columns target) {
            System.arraycopy(biomes, 0, target.biomes, 0, biomes.length);
            System.arraycopy(heights, 0, target.heights, 0, heights.length);
            System.arraycopy(beds, 0, target.beds, 0, beds.length);
            System.arraycopy(mountains, 0, target.mountains, 0, mountains.length);
            System.arraycopy(hosts, 0, target.hosts, 0, hosts.length);
            System.arraycopy(rivers, 0, target.rivers, 0, rivers.length);
            System.arraycopy(continents, 0, target.continents, 0, continents.length);
            System.arraycopy(volcanoes, 0, target.volcanoes, 0, volcanoes.length);
            System.arraycopy(grid, 0, target.grid, 0, grid.length);
            // RWG leaves the last bed unchanged when no column cuts a river.
            System.arraycopy(riverSample, 0, target.riverSample, 0, 3);
            if (!Float.isNaN(riverSample[3])) target.riverSample[3] = riverSample[3];
            // RWG only writes active center weights. The final two slots always receive ocean and river values.
            for (int i = 0; i < mapBiomes.length; i++) {
                if (mapBiomes[i] > 0f || i >= 256) target.mapBiomes[i] = mapBiomes[i];
            }
        }
    }

    private static class Manager extends ChunkManagerRealistic implements RwgSurface.Detached {

        private Manager(long seed, boolean continental, float climateWidth, float biomeWidth) {
            super(seed, continental, climateWidth, biomeWidth);
        }
    }

    private static class Sampler extends ChunkGeneratorRealistic
        implements RwgSurface.Detached, TerrainPipeline.Worker {

        private final Manager manager;
        private final Columns columns;
        private final RwgLandforms.Buffer landforms;
        private final RwgRivers rivers = new RwgRivers();
        private final NoiseGenerator warp;
        private RwgRivers.Field field;
        private final CellNoise paintCell;
        private final SurfaceBase[][] palette;
        private RwgPainting painting = new RwgPainting();
        private MapCandidates.Probe probe;
        private final long seed;
        private MapCandidates candidates;

        private Sampler(Manager manager, long seed, boolean continental, SurfaceBase[][] palette) {
            super(manager, seed, continental);
            this.manager = manager;
            this.palette = palette;
            paintCell = new CellNoise(seed, (short) 0);
            paintCell.setUseDistance(true);
            warp = RwgNoise.detachedNoise(seed);
            this.seed = seed;
            columns = ((Output) this).chunker$columns();
            landforms = manager instanceof RwgLandforms.Source source ? source.chunker$landforms() : null;
            if (landforms != null) landforms.collect();
        }

        @Override
        public void sampleBiomes(int x, int z) {
            Arrays.fill(columns.biomes, null);
            Arrays.fill(columns.mapBiomes, 0f);
            columns.riverSample[3] = Float.NaN;
            getNewNoise(manager, x << 4, z << 4, columns.biomes);
        }

        @Override
        public void buildTerrain(int x, int z) {
            field = rivers.detached(x, z, warp, seed);
            painting.build(x, z, columns, warp, paintCell, palette);
            painting.pack();
        }

        @Override
        public void findOrigins(int x, int z) {
            if (probe == null) probe = new MapCandidates.Probe();
            candidates = probe.scan(seed, x, z);
        }
    }

    private final long seed;
    private final boolean continental, simplex;
    private final float climateWidth, biomeWidth;
    private final Geometry geometry;
    private final int biomeX = MigrationConfig.biomeOffsetX;
    private final int biomeZ = MigrationConfig.biomeOffsetZ;
    private final int landX = MigrationConfig.landmassOffsetX;
    private final int landZ = MigrationConfig.landmassOffsetZ;
    private final TerrainPipeline<Sampler> pipeline = new TerrainPipeline<>(this::newSampler);
    private final RwgRivers.Field[] rivers = new RwgRivers.Field[16];
    private RealisticBiomeBase[] descriptors;
    private TerrainBase[] terrains;
    private SurfaceBase[][] palette;
    private RwgPainting painting;
    private long surfacesAttempted, surfacesCommitted, mapPlansCommitted;
    private int activeX, activeZ;
    private MapCandidates active;
    private boolean disabled;

    public RwgTerrain(long seed, boolean continental, float climateWidth, float biomeWidth, boolean simplex) {
        this.seed = seed;
        this.continental = continental;
        this.climateWidth = climateWidth;
        this.biomeWidth = biomeWidth;
        this.simplex = simplex;
        geometry = continental ? Geometry.current() : null;
        disabled = ClimateBandConfig.enabled;
    }

    private Sampler newSampler() {
        return RwgNoise.withMode(
            simplex,
            () -> new Sampler(new Manager(seed, continental, climateWidth, biomeWidth), seed, continental, palette));
    }

    // Only the bundled RWG terrain functions have been checked for read-only use of shared biome descriptors.
    private boolean supportedBiomes() {
        descriptors = new RealisticBiomeBase[256];
        terrains = new TerrainBase[descriptors.length];
        for (int id = 0; id < descriptors.length; id++) {
            var biome = RealisticBiomeBase.getBiome(id);
            descriptors[id] = biome;
            if (biome == null) continue;
            if (biome.getClass() == RealisticBiomeSupport.class) {
                var terrain = ((RealisticBiomeSupport) biome).terrain;
                if (terrain == null || !terrain.getClass()
                    .getPackageName()
                    .equals("rwg2.terrain")) return false;
                terrains[id] = terrain;
            } else if (!biome.getClass()
                .getName()
                .startsWith("rwg2.biomes.realistic.")) return false;
        }
        palette = RwgPainting.capture(descriptors);
        return true;
    }

    public boolean matches(long worldSeed, boolean continents, NoiseGenerator noise, CellNoise cell) {
        return !disabled && seed == worldSeed
            && continental == continents
            && RwgNoise.supports(noise)
            && RwgNoise.simplex(noise) == simplex
            && cell.getClass() == CellNoise.class
            && cell.getSeed() == seed
            && cell.isUseDistance()
            && cell.getDistanceMethod() == 0;
    }

    private boolean valid() {
        return !ClimateBandConfig.enabled && biomeX == MigrationConfig.biomeOffsetX
            && biomeZ == MigrationConfig.biomeOffsetZ
            && landX == MigrationConfig.landmassOffsetX
            && landZ == MigrationConfig.landmassOffsetZ
            && (!continental || geometry.equals(Geometry.current()));
    }

    public boolean prepare(int chunkX, int chunkZ, Executor executor, boolean ahead) {
        if (disabled) return false;
        if (pipeline.ready(chunkX, chunkZ)) return true;
        return ahead && schedule(List.of(new ChunkPos(chunkX, chunkZ)), executor);
    }

    private boolean unchanged() {
        if (!valid()) return false;
        if (descriptors == null) return supportedBiomes();
        for (int i = 0; i < descriptors.length; i++) {
            var biome = descriptors[i];
            if (biome != RealisticBiomeBase.getBiome(i)) return false;
            if (biome instanceof RealisticBiomeSupport support && support.terrain != terrains[i]) return false;
        }
        return true;
    }

    public boolean schedule(List<ChunkPos> required, Executor executor) {
        if (disabled) return false;
        if (unchanged() && pipeline.schedule(required, executor, MapPlanning::scheduled)) return true;
        disabled = true;
        clear();
        return false;
    }

    public void clear() {
        pipeline.clear();
        Arrays.fill(rivers, null);
        descriptors = null;
        terrains = null;
        palette = null;
        painting = null;
        active = null;
    }

    public boolean apply(int x, int z, Columns target) {
        return apply(x, z, target, null);
    }

    public boolean apply(int x, int z, Columns target, RwgLandforms.Buffer landforms) {
        return apply(x, z, target, landforms, null);
    }

    public boolean apply(int x, int z, Columns target, RwgLandforms.Buffer landforms, Block[] blocks) {
        active = null;
        if (painting != null) painting.discard();
        if (disabled || ((x | z) & 15) != 0 || !valid()) return false;
        var result = pipeline.takeTerrain(x >> 4, z >> 4);
        if (result == null) return false;
        var worker = result.worker();
        if (!unchanged()) {
            disabled = true;
            clear();
            return false;
        }
        if (blocks != null) {
            // Swap ownership rather than lending a worker's arrays across Forge callbacks.
            var spare = painting;
            painting = worker.painting;
            worker.painting = spare == null ? new RwgPainting() : spare;
            painting.copyTerrain(blocks);
        }
        worker.columns.copyTo(target);
        if (worker.landforms != null) worker.landforms.transferTo(landforms);
        active = result.originsReady() ? worker.candidates : null;
        activeX = x >> 4;
        activeZ = z >> 4;
        rivers[riverSlot(x, z)] = worker.field;
        return true;
    }

    public boolean paint(int x, int z, Block[] blocks, byte[] metadata, BiomeGenBase[] base, Random random,
        Columns columns) {
        if (disabled || painting == null || x != activeX || z != activeZ || !valid()) return false;
        surfacesAttempted++;
        if (!painting.commit(x, z, blocks, metadata, base, random, columns, palette)) return false;
        surfacesCommitted++;
        return true;
    }

    public TerrainSections sections() {
        return painting == null ? null : painting.sections();
    }

    private static int riverSlot(int x, int z) {
        return (x >> 4 & 3) | (z >> 4 & 3) << 2;
    }

    public RwgRivers.Field rivers(int x, int z) {
        var field = rivers[riverSlot(x, z)];
        return field != null && field.contains(x, z) && !disabled ? field : null;
    }

    public MapCandidates candidates(World world, int x, int z) {
        var plan = candidates(x, z);
        if (plan != null || disabled) return plan;
        // The map pass can be ready even if terrain was generated synchronously. Reuse the
        // single claimed plan for both caves and mineshafts in this provider call.
        var ready = MapPlanning.take(world, x, z);
        if (ready != null) {
            mapPlansCommitted++;
            activeX = x;
            activeZ = z;
            active = ready;
        }
        return ready;
    }

    public MapCandidates candidates(int x, int z) {
        return x == activeX && z == activeZ ? active : null;
    }
}
