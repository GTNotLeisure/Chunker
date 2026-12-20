package dev.chunker.integration.vegetation;

import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReferenceArray;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.init.Blocks;
import net.minecraft.world.biome.BiomeDecorator;
import net.minecraft.world.biome.BiomeGenBase;

import cpw.mods.fml.common.registry.GameRegistry;
import dev.chunker.area.ChunkPos;
import dev.chunker.terrain.TerrainFrame;
import rwg2.biomes.realistic.RealisticBiomeBase;
import rwg2.biomes.realistic.ocean.RealisticBiomeOcean;
import rwg2.biomes.realistic.support.RealisticBiomeFungiCanyonIsland;
import rwg2.support.RealisticBiomeSupport;
import rwg2.support.edit.EditRiverOasis;
import rwg2.util.NoiseGenerator;
import rwg2.util.OpenSimplexNoise;
import rwg2.util.PerlinNoise;
import rwg2.util.PoissonPointNoise;
import rwg2.world.ChunkManagerRealistic;
import rwg2.world.RwgWorldSavedData;

public class RwgVegetation {

    private static final long RAIN_FOREST_SALT = 0x3C6EF372FE94F82BL;
    private static final int SACRED_OAK_CHANCE = 450;
    private static final int GRID_SIDE = 64;
    private static final int ORIGIN_SIDE = 32;
    private static final float[] STRENGTH = strengths();
    private final long seed, scaleX, scaleZ;
    private final NoiseGenerator noise;
    private final PoissonPointNoise giants;
    private final long grass = material(Blocks.grass, 0);
    private final long dirt = material(Blocks.dirt, 0);
    private final long sand = material(Blocks.sand, 0);
    private final long snow = material(Blocks.snow, 0);
    private final long layer = material(Blocks.snow_layer, 0);
    private final long cactus = material(Blocks.cactus, 0);
    private final long[] trunks = new long[Form.values().length];
    private final long[] foliage = new long[trunks.length];
    private final Decoration[] decorations = new Decoration[256];
    private final AtomicReferenceArray<GridPoint> grid = new AtomicReferenceArray<>(GRID_SIDE * GRID_SIDE);
    private final AtomicReferenceArray<Origin> origins = new AtomicReferenceArray<>(ORIGIN_SIDE * ORIGIN_SIDE);

    private record GridPoint(int x, int z, int biomeId) {}

    private static class Plant {

        private final int x, z;
        private final Form form;
        private final int shape;
        private final RealisticBiomeBase biome;
        private volatile int anchor = Integer.MIN_VALUE;

        private Plant(int x, int z, Form form, int shape, RealisticBiomeBase biome) {
            this.x = x;
            this.z = z;
            this.form = form;
            this.shape = shape;
            this.biome = biome;
        }

        private int anchor(ChunkManagerRealistic manager) {
            // Neighboring plots share the root height. Concurrent misses sample the same seed on separate managers.
            int height = anchor;
            if (height == Integer.MIN_VALUE) {
                height = (int) manager.getNoiseAt(x, z);
                anchor = height;
            }
            return height;
        }
    }

    private record Origin(int x, int z, Plant[] plants) {}

    private enum Form {

        SHRUB(0, 2, 3, 1),
        OAK(0, 2, 5, 3),
        BIRCH(2, 2, 5, 3),
        PINE(1, 2, 7, 8),
        SPRUCE(1, 2, 5, 5),
        REDWOOD(1, 4, 26, 14),
        JUNGLE(3, 3, 8, 7),
        GIANT(3, 6, 27, 15),
        PALM(3, 4, 11, 4),
        ACACIA(4, 3, 6, 3),
        TALL_ACACIA(4, 4, 12, 5),
        MANGROVE(0, 3, 5, 4),
        SACRED_OAK(0, 8, 50, 1),
        TROPICAL(3, 3, 8, 8),
        FUNGI(0, 4, 5, 20),
        HEATH_SHRUB(0, 2, 3, 1),
        CACTUS(0, 0, 1, 3);

        private final int species, radius, minimum, spread;

        Form(int species, int radius, int minimum, int spread) {
            this.species = species;
            this.radius = radius;
            this.minimum = minimum;
            this.spread = spread;
        }
    }

    private record Decoration(int attempts, Form[] forms, boolean oasis, int soil) {

        private static Decoration snapshot(RealisticBiomeBase biome) {
            var base = biome.baseBiome;
            boolean oasis = false;
            if (biome instanceof RealisticBiomeSupport support && support.edits != null) {
                for (var edit : support.edits) if (edit instanceof EditRiverOasis) {
                    oasis = true;
                    break;
                }
            }
            var decorator = decorator(base);
            int attempts = decorator == null ? 0 : Math.clamp(decorator.treesPerChunk, 0, 32);
            // Optional biomes can be remapped to arbitrary IDs. Read their form mix only once per world.
            Form[] forms = switch (base.getClass()
                .getSimpleName()) {
                case "BiomeGenSacredSprings" -> new Form[] { Form.SACRED_OAK };
                case "BiomeGenShrubland", "BiomeGenTundra", "BiomeGenBrushland", "BiomeGenOutback", "BiomeGenChaparral" -> new Form[] {
                    Form.SHRUB };
                case "BiomeGenFungiForest" -> new Form[] { Form.FUNGI, Form.SHRUB };
                case "BiomeGenBambooForest", "BiomeGenEucalyptusForest" -> new Form[] { Form.JUNGLE, Form.SHRUB };
                case "BiomeGenTropicalRainforest" -> new Form[] { Form.JUNGLE, Form.TROPICAL, Form.TROPICAL,
                    Form.TROPICAL, Form.TROPICAL };
                case "BiomeGenHeathland" -> new Form[] { Form.HEATH_SHRUB, Form.SHRUB, Form.OAK };
                case "BiomeGenConiferousForest", "BiomeGenConiferousForestSnow", "BiomeGenBorealForest", "BiomeGenFen", "BiomeGenMountain" -> new Form[] {
                    Form.PINE, Form.SPRUCE };
                case "BiomeGenJadeCliffs", "BiomeGenShield", "BiomeGenTemperateRainforest", "BiomeGenMeadow" -> new Form[] {
                    Form.PINE, Form.SHRUB };
                case "BiomeGenBayou", "BiomeGenWetland", "BiomeGenBog", "BiomeGenSludgepit" -> new Form[] {
                    Form.MANGROVE, Form.SHRUB };
                case "BiomeGenRedwoodForest" -> new Form[] { Form.REDWOOD, Form.SHRUB, Form.SHRUB, Form.SHRUB };
                default -> null;
            };
            var top = base.topBlock;
            boolean soil = top != null && (top.getMaterial() == Material.grass || top.getMaterial() == Material.ground);
            return new Decoration(attempts, forms, oasis, soil ? Block.getIdFromBlock(top) : -1);
        }

        // BOPBiome hides the vanilla field with a more specific public decorator. Avoid an optional dependency.
        private static BiomeDecorator decorator(BiomeGenBase base) {
            for (var field : base.getClass()
                .getFields()) {
                if (field.getDeclaringClass() == BiomeGenBase.class || Modifier.isStatic(field.getModifiers())
                    || !BiomeDecorator.class.isAssignableFrom(field.getType())) continue;
                try {
                    if (field.get(base) instanceof BiomeDecorator decorator) return decorator;
                } catch (IllegalAccessException ignored) {
                    // A non-public declaring class may expose an inaccessible field.
                }
            }
            return base.theBiomeDecorator;
        }
    }

    /** Snapshot registry-dependent data once on the server thread. */
    public RwgVegetation(long seed) {
        this.seed = seed;
        var random = new Random(seed);
        scaleX = random.nextLong() / 2 * 2 + 1;
        scaleZ = random.nextLong() / 2 * 2 + 1;
        noise = switch (RwgWorldSavedData.getNoiseImplementation()) {
            case OPENSIMPLEX, DYNAMICOPENSIMPLEX -> new OpenSimplexNoise(seed);
            default -> new PerlinNoise(seed);
        };
        giants = new PoissonPointNoise(seed ^ RAIN_FOREST_SALT, 12, 2);
        for (var form : Form.values()) {
            int species = form.species;
            trunks[form.ordinal()] = material(species < 4 ? Blocks.log : Blocks.log2, species & 3);
            foliage[form.ordinal()] = material(species < 4 ? Blocks.leaves : Blocks.leaves2, species & 3);
        }
        biomeMaterials(Form.SACRED_OAK, "logs1", 0, "colorizedLeaves1", 0);
        biomeMaterials(Form.TROPICAL, "logs4", 3, "colorizedLeaves2", 2);
        biomeMaterials(Form.HEATH_SHRUB, "logs4", 2, "leaves4", 1);
        for (int id = 0; id < decorations.length; id++) {
            var biome = RealisticBiomeBase.getBiome(id);
            if (biome == null || biome.baseBiome == null) continue;
            decorations[id] = Decoration.snapshot(biome);
        }
    }

    private void biomeMaterials(Form form, String logName, int logMeta, String leafName, int leafMeta) {
        var log = GameRegistry.findBlock("BiomesOPlenty", logName);
        var leaves = GameRegistry.findBlock("BiomesOPlenty", leafName);
        if (log == null || leaves == null) return;
        trunks[form.ordinal()] = material(log, logMeta);
        foliage[form.ordinal()] = material(leaves, leafMeta);
    }

    private static long material(Block block, int metadata) {
        return TerrainFrame.state(Block.getIdFromBlock(block), metadata);
    }

    public long[] sample(ChunkPos pos, long[] surface, RealisticBiomeBase[] biomeData, ChunkManagerRealistic manager) {
        var plot = new Plot(pos.x() << 4, pos.z() << 4, surface, biomeData, manager);
        // Live Forge hooks may consume additional random numbers during decoration.
        // Population starts eight blocks into the source chunk. Four origins cover every intersecting crown.
        for (int z = pos.z() - 1; z <= pos.z(); z++) {
            for (int x = pos.x() - 1; x <= pos.x(); x++) {
                for (var plant : origin(manager, x, z).plants) plot.grow(plant);
            }
        }
        return plot.finish();
    }

    private static float[] strengths() {
        // Match RWG2's repeated float addition, including the final clamp, for every possible 9x9 tally.
        var result = new float[82];
        for (int i = 1; i < result.length; i++) result[i] = Math.min(1f, result[i - 1] + .01234569f);
        return result;
    }

    private static int slot(int x, int z, int side) {
        return (z & (side - 1)) * side + (x & (side - 1));
    }

    // Adjacent origins share 72 of 81 samples. Cache immutable values, never a worker's mutable manager.
    private int biomeAt(ChunkManagerRealistic manager, int cx, int cz) {
        int index = slot(cx, cz, GRID_SIDE);
        var cached = grid.get(index);
        if (cached != null && cached.x == cx && cached.z == cz) return cached.biomeId;
        var biome = manager.getBiomeDataAt((cx << 4) + 24, (cz << 4) + 24);
        int id = biome == null ? -1 : biome.biomeID;
        grid.set(index, new GridPoint(cx, cz, id));
        return id;
    }

    private Origin origin(ChunkManagerRealistic manager, int cx, int cz) {
        int index = slot(cx, cz, ORIGIN_SIDE);
        var cached = origins.get(index);
        if (cached != null && cached.x == cx && cached.z == cz) return cached;

        var counts = new byte[decorations.length];
        for (int bx = cx - 4; bx <= cx + 4; bx++) {
            for (int bz = cz - 4; bz <= cz + 4; bz++) {
                int id = biomeAt(manager, bx, bz);
                if (id >= 0) counts[id]++;
            }
        }
        int x = cx << 4, z = cz << 4;
        float river = -manager.getRiverStrength(x + 16, z + 16);
        var random = new Random((cx * scaleX + cz * scaleZ) ^ seed);
        var plants = new ArrayList<Plant>();
        // RWG2 calls biome decorators in internal ID order. A support biome uses its entire decorator above 30%.
        for (int id = 0; id < counts.length; id++) {
            if (counts[id] == 0 || decorations[id] == null) continue;
            var biome = RealisticBiomeBase.getBiome(id);
            if (biome instanceof RealisticBiomeOcean) continue;
            float strength = STRENGTH[counts[id]];
            if (biome == RealisticBiomeBase.rainForestHigh) {
                rainforest(plants, random, x + 8, z + 8, strength);
                continue;
            }
            if (biome == RealisticBiomeBase.savanna || biome == RealisticBiomeBase.savannaForest) {
                savanna(plants, random, x, z, biome, strength, river);
                continue;
            }
            var decoration = decorations[id];
            boolean support = biome instanceof RealisticBiomeSupport
                || biome instanceof RealisticBiomeFungiCanyonIsland;
            float density = support ? (strength > .3f ? decoration.attempts : 0)
                : density(biome, x, z, river) * strength;
            if (biome == RealisticBiomeBase.coastOasis) density = strength > .7f ? 12 * strength : 0;
            int attempts = (int) Math.ceil(density);
            int oasis = decoration.oasis && river > .86f ? (int) Math.ceil(10f * strength) : 0;
            for (int i = 0; i < attempts + oasis; i++) {
                int worldX = x + random.nextInt(16) + 8;
                int worldZ = z + random.nextInt(16) + 8;
                int shape = random.nextInt() & Integer.MAX_VALUE;
                var form = i < attempts ? species(biome, shape, river) : shape % 4 == 0 ? Form.ACACIA : Form.SHRUB;
                plants.add(new Plant(worldX, worldZ, form, shape, biome));
            }
        }
        var result = new Origin(cx, cz, plants.toArray(new Plant[0]));
        origins.set(index, result);
        return result;
    }

    private void savanna(List<Plant> plants, Random random, int x, int z, RealisticBiomeBase biome, float strength,
        float river) {
        boolean forest = biome == RealisticBiomeBase.savannaForest;
        boolean waterside = river > .8f;
        boolean grove = forest ? Math.abs(noise.noise2((x + 1000f) / 150f, z / 150f)) < .25f
            : noise.noise2(x / 180f, z / 180f) > .20f;
        if (!waterside && !grove) {
            int chance = 3 - (int) (noise.noise2(x / 100f, z / 100f) * 7);
            if (chance > 0 && random.nextInt(chance) != 0) return;
        }
        float attempts = waterside ? 15 * strength : grove ? 7 * strength : 1;
        for (int i = 0; i < attempts; i++) {
            int px = x + random.nextInt(16) + 8;
            int pz = z + random.nextInt(16) + 8;
            boolean shrub = waterside ? random.nextInt(3) != 0 : grove ? random.nextInt(9) == 0 : random.nextBoolean();
            Form tree = waterside || grove ? Form.TALL_ACACIA : Form.ACACIA;
            if (!shrub && tree == Form.TALL_ACACIA && random.nextInt(forest && waterside ? 10 : 7) == 0)
                tree = Form.ACACIA;
            plants.add(new Plant(px, pz, shrub ? Form.SHRUB : tree, random.nextInt(Integer.MAX_VALUE), biome));
        }
    }

    private float density(RealisticBiomeBase biome, int x, int z, float river) {
        if (biome == RealisticBiomeBase.woodhills || biome == RealisticBiomeBase.woodmountains)
            return Math.max(0, noise.noise2(x / 80f, z / 80f) * 20f + 2f);
        if (biome == RealisticBiomeBase.taigaHills) return Math.max(0, noise.noise2(x / 100f, z / 100f) * 12f + 5f);
        if (biome == RealisticBiomeBase.taigaPlains)
            return Math.max(0, (noise.noise2(x / 100f, z / 100f) * 6f + .8f) * 4f);
        if (biome == RealisticBiomeBase.snowHills || biome == RealisticBiomeBase.snowRivers) return Math
            .max(0, noise.noise2(x / 100f, z / 100f) * 10f + (biome == RealisticBiomeBase.snowHills ? 1 : -1));
        if (biome == RealisticBiomeBase.tundraHills) return river > .75f ? 6 : 1;
        if (biome == RealisticBiomeBase.tundraPlains || biome == RealisticBiomeBase.snowLakes) return 2;
        if (biome == RealisticBiomeBase.polar) return river > .86f ? 1 : 0;
        if (biome == RealisticBiomeBase.redwood || biome == RealisticBiomeBase.redwoodSnow
            || biome == RealisticBiomeBase.darkRedwood
            || biome == RealisticBiomeBase.darkRedwoodPlains) {
            boolean dark = biome == RealisticBiomeBase.darkRedwood || biome == RealisticBiomeBase.darkRedwoodPlains;
            float count = noise.noise2(x / 80f, z / 80f) * (dark ? 60 : 40)
                + (biome == RealisticBiomeBase.darkRedwoodPlains ? -15 : 10);
            return count > 5 ? (dark ? 3 : 6) + count / 10f : 1;
        }
        if (biome == RealisticBiomeBase.hotForest || biome == RealisticBiomeBase.hotRedwood)
            return Math.max(0, (noise.noise2((x + 16) / 60f, (z + 16) / 60f) * 6f + .2f) * 4f);
        if (biome == RealisticBiomeBase.oasis) return 4;
        if (biome == RealisticBiomeBase.redDesertOasis) return 3;
        if (biome == RealisticBiomeBase.mesaPlains || biome == RealisticBiomeBase.canyonForest) return 6;
        if (biome == RealisticBiomeBase.duneValleyForest) return 8;
        if (biome == RealisticBiomeBase.stoneMountains || biome == RealisticBiomeBase.stoneMountainsCactus
            || biome == RealisticBiomeBase.savannaDunes
            || biome == RealisticBiomeBase.redDesertMountains
            || biome == RealisticBiomeBase.mesa
            || biome == RealisticBiomeBase.desert
            || biome == RealisticBiomeBase.duneValley
            || biome == RealisticBiomeBase.desertMountains) return river > .86f ? 10 : 2;
        if (biome == RealisticBiomeBase.coastMangrove || biome == RealisticBiomeBase.jungleCanyon) return 5;
        if (biome == RealisticBiomeBase.islandTropical) return 8;
        if (biome == RealisticBiomeBase.redwoodJungle)
            return 3 + Math.max(0, noise.noise2(x / 80f, z / 80f) * 34f + 10f) / 3f;
        if (biome == RealisticBiomeBase.jungleHills) return 2;
        if (biome == RealisticBiomeBase.canyon || biome == RealisticBiomeBase.hotPlainsCanyonIsland) return 3;
        return decorations[biome.biomeID].attempts;
    }

    private Form species(RealisticBiomeBase biome, int random, float river) {
        var decoration = decorations[biome.biomeID];
        if (decoration.forms != null) {
            var form = decoration.forms[random % decoration.forms.length];
            return form == Form.SACRED_OAK && random % SACRED_OAK_CHANCE != 0 ? Form.SHRUB : form;
        }
        if (biome == RealisticBiomeBase.coastMangrove) return Form.MANGROVE;
        if (biome == RealisticBiomeBase.redwoodJungle || biome == RealisticBiomeBase.jungleHills
            || biome == RealisticBiomeBase.jungleCanyon) return random % 4 == 0 ? Form.GIANT : Form.JUNGLE;
        if (biome == RealisticBiomeBase.islandTropical) return random % 3 == 0 ? Form.PALM : Form.JUNGLE;
        if (biome == RealisticBiomeBase.oasis || biome == RealisticBiomeBase.redDesertOasis
            || biome == RealisticBiomeBase.coastOasis)
            return random % 4 != 0 ? Form.SHRUB : random % 24 == 0 ? Form.PALM : Form.ACACIA;
        if (biome == RealisticBiomeBase.redwood || biome == RealisticBiomeBase.redwoodSnow
            || biome == RealisticBiomeBase.darkRedwood
            || biome == RealisticBiomeBase.darkRedwoodPlains)
            return random % 5 == 0 ? Form.REDWOOD : random % 3 == 0 ? Form.PINE : Form.OAK;
        if (biome == RealisticBiomeBase.taigaHills || biome == RealisticBiomeBase.taigaPlains
            || biome.baseBiome.temperature < .15f) return random % 4 == 0 ? Form.SPRUCE : Form.PINE;
        if (biome == RealisticBiomeBase.canyon || biome == RealisticBiomeBase.hotPlainsCanyonIsland)
            return random % 2 == 0 ? Form.CACTUS : Form.SHRUB;
        if (biome == RealisticBiomeBase.desert || biome == RealisticBiomeBase.duneValley
            || biome == RealisticBiomeBase.desertMountains
            || biome == RealisticBiomeBase.redDesertMountains
            || biome == RealisticBiomeBase.mesa
            || biome == RealisticBiomeBase.stoneMountainsCactus)
            return river <= .86f ? Form.CACTUS : random % 4 == 0 ? Form.ACACIA : Form.SHRUB;
        if (biome == RealisticBiomeBase.savannaDunes || biome == RealisticBiomeBase.canyonForest
            || biome == RealisticBiomeBase.mesaPlains
            || biome == RealisticBiomeBase.stoneMountains
            || biome == RealisticBiomeBase.duneValleyForest)
            return random % 3 != 0 ? Form.SHRUB : random % 5 == 0 ? Form.TALL_ACACIA : Form.ACACIA;
        return random % 6 == 0 ? Form.BIRCH : random % 7 == 0 ? Form.SHRUB : Form.OAK;
    }

    private void rainforest(List<Plant> plants, Random random, int x, int z, float strength) {
        double cell = giants.getCellSize();
        double[] point = new double[2];
        for (int cz = (int) Math.floor(z / cell); cz <= (int) Math.floor((z + 15) / cell); cz++) {
            for (int cx = (int) Math.floor(x / cell); cx <= (int) Math.floor((x + 15) / cell); cx++) {
                for (int round = 0; round < giants.getRounds(); round++) {
                    synchronized (giants) {
                        if (!giants.isAccepted(cx, cz, round)) continue;
                        giants.getCandidate(cx, cz, round, point);
                    }
                    int px = (int) Math.floor(point[0]), pz = (int) Math.floor(point[1]);
                    if (px >= x && px < x + 16 && pz >= z && pz < z + 16 && random.nextFloat() < strength) plants.add(
                        new Plant(
                            px,
                            pz,
                            Form.GIANT,
                            random.nextInt(Integer.MAX_VALUE),
                            RealisticBiomeBase.rainForestHigh));
                }
            }
        }
    }

    private class Plot {

        private final int x, z;
        private final long[] ground;
        private final RealisticBiomeBase[] biomes;
        private final ChunkManagerRealistic manager;
        private long[] crowns, wood;
        private BitSet snowCaps;

        private Plot(int x, int z, long[] ground, RealisticBiomeBase[] biomes, ChunkManagerRealistic manager) {
            this.x = x;
            this.z = z;
            this.ground = ground;
            this.biomes = biomes;
            this.manager = manager;
        }

        private boolean outside(int px, int pz, int radius) {
            return px < x - radius || px > x + 15 + radius || pz < z - radius || pz > z + 15 + radius;
        }

        private boolean touchesBorder(int px, int pz, int radius) {
            return px < x + radius || px > x + 15 - radius || pz < z + radius || pz > z + 15 - radius;
        }

        private void grow(Plant plant) {
            int px = plant.x, pz = plant.z;
            var form = plant.form;
            int radius = form.radius;
            if (outside(px, pz, radius)) return;
            int random = plant.shape;
            var biome = plant.biome;
            int dx = px - x, dz = pz - z;
            boolean rooted = (dx | dz) >= 0 && dx < 16 && dz < 16;
            int root = dz * 16 + dx;
            int base = rooted ? height(root) : 0;
            int height = form.minimum + (random >>> 7) % form.spread;
            if (form == Form.CACTUS) {
                if (base >= 62 && base < 120 && TerrainFrame.id(ground[root] >>> 18) == TerrainFrame.id(sand))
                    stem(dx, dz, base + 1, base + height, cactus);
                return;
            }
            boolean broad = form == Form.ACACIA || form == Form.TALL_ACACIA;
            boolean mangrove = form == Form.MANGROVE;
            boolean shrub = form == Form.SHRUB || form == Form.HEATH_SHRUB;
            int y = base;
            if (rooted) {
                long state = ground[root] >>> 18;
                var local = biomes[root] == null ? null : decorations[biomes[root].biomeID];
                boolean sandy = TerrainFrame.id(state) == TerrainFrame.id(sand);
                boolean soil = state == grass || TerrainFrame.id(state) == TerrainFrame.id(dirt)
                    || local != null && TerrainFrame.id(state) == local.soil
                    || state == snow
                    || TerrainFrame.id(state) == TerrainFrame.id(layer);
                boolean dryAcacia = broad && biome != RealisticBiomeBase.oasis
                    && biome != RealisticBiomeBase.redDesertOasis;
                if (!soil && !(sandy && (dryAcacia || mangrove || form == Form.PALM || form == Form.GIANT))) return;
                if (base < (mangrove ? 61 : 62)) return;
                // Border anchors share the coordinate noise unless the local ground would detach the tree.
                if (!shrub && touchesBorder(px, pz, radius)) {
                    int anchor = plant.anchor(manager);
                    if (Math.abs(base - anchor) <= 2) y = anchor;
                }
            } else {
                // Ignore isolated crowns projected from an incompatible slope or a distant river bank.
                y = plant.anchor(manager);
                int edge = Math.clamp(dz, 0, 15) * 16 + Math.clamp(dx, 0, 15);
                if (Math.abs(height(edge) - y) > radius + 2) return;
            }
            if (y < (mangrove ? 61 : 62) || y > 200) return;
            if (biome == RealisticBiomeBase.oasis && y >= 70) return;
            if (biome == RealisticBiomeBase.coastOasis && (y < 65 || y >= 89)) return;
            if (y >= 120 && form != Form.GIANT && form != Form.JUNGLE && !(biome instanceof RealisticBiomeSupport))
                return;
            boolean snowy = biome.baseBiome.temperature < .15f;
            int material = form.ordinal();
            if (shrub) {
                shrub(dx, dz, y, random, material, snowy);
                return;
            }
            boolean conifer = form == Form.PINE || form == Form.SPRUCE || form == Form.REDWOOD;
            int top = y + height;
            int depth = conifer ? height * 2 / 3 : broad ? 1 : form == Form.SACRED_OAK ? 18 : radius + 1;
            int firstX = Math.max(-radius, -dx), lastX = Math.min(radius, 15 - dx);
            int firstZ = Math.max(-radius, -dz), lastZ = Math.min(radius, 15 - dz);
            for (int oz = firstZ; oz <= lastZ; oz++) {
                for (int ox = firstX; ox <= lastX; ox++) {
                    int cx = dx + ox, cz = dz + oz;
                    int distance = ox * ox + oz * oz;
                    int variation = (random ^ ox * 73 ^ oz * 151) & 3;
                    if (distance > radius * radius + (variation == 0 ? -1 : 1)) continue;
                    int drop = conifer ? (int) (Math.sqrt(distance) * (depth - 1) / radius)
                        : broad ? 0 : distance / (radius + 1);
                    if (form == Form.PALM && ox != 0 && oz != 0 && Math.abs(ox) != Math.abs(oz)) continue;
                    int ceiling = top - drop - (variation == 0 && distance > 1 ? 1 : 0);
                    int floor = form == Form.PALM ? ceiling : top - depth + (conifer ? 0 : drop / 2);
                    if (floor > ceiling) floor = ceiling;
                    leaf(cz * 16 + cx, floor, ceiling, foliage[material], snowy);
                }
            }
            if (rooted) {
                stem(dx, dz, base + 1, top - 1, trunks[material]);
                if (form == Form.GIANT) stem(dx + 1, dz + 1, base + 1, top - depth / 2, trunks[material]);
                if (form == Form.REDWOOD || form == Form.SACRED_OAK)
                    stem(dx + 1, dz, base + 1, top - depth / 2, trunks[material]);
                if (form == Form.SACRED_OAK) {
                    stem(dx, dz + 1, base + 1, top - depth / 2, trunks[material]);
                    stem(dx + 1, dz + 1, base + 1, top - depth / 2, trunks[material]);
                }
            }
        }

        private void shrub(int dx, int dz, int y, int random, int material, boolean snowy) {
            // WorldGenShrub builds three successively smaller square layers with random corners.
            int firstX = Math.max(-2, -dx), lastX = Math.min(2, 15 - dx);
            int firstZ = Math.max(-2, -dz), lastZ = Math.min(2, 15 - dz);
            for (int oz = firstZ; oz <= lastZ; oz++) {
                for (int ox = firstX; ox <= lastX; ox++) {
                    int cx = dx + ox, cz = dz + oz;
                    int radius = Math.max(Math.abs(ox), Math.abs(oz));
                    int high = y + 3 - radius;
                    if (Math.abs(ox) == Math.abs(oz) && ((random >>> ((oz + 2) * 5 + ox + 2)) & 1) == 0) high--;
                    leaf(cz * 16 + cx, y + 1, high, foliage[material], snowy);
                }
            }
            stem(dx, dz, y + 1, y + 1, trunks[material]);
        }

        private int height(int index) {
            return ((int) (ground[index] >>> 9) & 511) - 1;
        }

        private int floor(int index) {
            return Math.max(height(index) + 1, (int) ground[index] & 511);
        }

        private void stem(int dx, int dz, int low, int high, long state) {
            if ((dx | dz) < 0 || dx > 15 || dz > 15) return;
            int index = dz * 16 + dx;
            low = Math.max(low, floor(index));
            high = Math.min(255, high);
            if (low > high) return;
            if (wood == null) wood = new long[TerrainFrame.COLUMNS];
            if (wood[index] == 0 || TerrainFrame.maxY(wood[index]) < high)
                wood[index] = TerrainFrame.span(index, low, high, state);
        }

        private void leaf(int index, int low, int high, long state, boolean snowy) {
            low = Math.max(low, floor(index));
            high = Math.min(255, high);
            if (low > high) return;
            if (crowns == null) crowns = new long[TerrainFrame.COLUMNS];
            if (crowns[index] != 0 && TerrainFrame.maxY(crowns[index]) >= high) return;
            crowns[index] = TerrainFrame.span(index, low, high, state);
            if (snowy && snowCaps == null) snowCaps = new BitSet(TerrainFrame.COLUMNS);
            if (snowCaps != null) snowCaps.set(index, snowy && high < 255);
        }

        private long[] finish() {
            if (crowns == null && wood == null) return null;
            int count = 0;
            if (crowns != null) for (long span : crowns) if (span != 0) count++;
            if (wood != null) for (long span : wood) if (span != 0) count++;
            if (snowCaps != null) count += snowCaps.cardinality();
            long[] result = new long[count];
            int i = 0;
            if (crowns != null) for (long span : crowns) if (span != 0) result[i++] = span;
            if (snowCaps != null) {
                for (int index = snowCaps.nextSetBit(0); index >= 0; index = snowCaps.nextSetBit(index + 1)) {
                    int y = TerrainFrame.maxY(crowns[index]) + 1;
                    result[i++] = TerrainFrame.span(index, y, y, layer);
                }
            }
            if (wood != null) for (long span : wood) if (span != 0) result[i++] = span;
            return result;
        }
    }
}
