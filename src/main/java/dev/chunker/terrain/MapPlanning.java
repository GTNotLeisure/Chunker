package dev.chunker.terrain;

import java.util.List;
import java.util.Optional;

import net.minecraft.world.World;

import dev.chunker.api.worldgen.ChunkStatus;
import dev.chunker.api.worldgen.GenerationStep;
import dev.chunker.area.ChunkPos;
import dev.chunker.worldgen.GenerationRuntime;

/** A regular stage registration shared by supported RWG providers. No world reference enters the probe. */
public class MapPlanning {

    private static final ThreadLocal<MapCandidates.Probe> PROBES = ThreadLocal.withInitial(MapCandidates.Probe::new);
    private static final GenerationStep<Optional<MapCandidates>> REFERENCES = GenerationStep.registerProvider(
        "chunker:map_references",
        ChunkStatus.STRUCTURE_REFERENCES,
        world -> world.generator()
            .equals("rwg2.world.ChunkGeneratorRealistic"),
        List.of(),
        region -> Optional.ofNullable(
            PROBES.get()
                .scan(
                    region.world()
                        .seed(),
                    region.chunkX(),
                    region.chunkZ())));

    private MapPlanning() {}

    // Force registration during mod initialization, before the per-server snapshot.
    public static GenerationStep<Optional<MapCandidates>> references() {
        return REFERENCES;
    }

    public static boolean scheduled(ChunkPos pos) {
        return GenerationRuntime.scheduled(REFERENCES, pos);
    }

    public static MapCandidates take(World world, int x, int z) {
        return REFERENCES.take(world, x, z)
            .orElseGet(Optional::empty)
            .orElse(null);
    }
}
