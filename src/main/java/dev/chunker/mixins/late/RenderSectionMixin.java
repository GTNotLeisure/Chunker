package dev.chunker.mixins.late;

import org.embeddedt.embeddium.impl.render.chunk.RenderSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;

import dev.chunker.client.NearTerrain;

@Pseudo
@Mixin(value = RenderSection.class, remap = false)
public abstract class RenderSectionMixin implements NearTerrain.Section {

    @Unique
    private long chunker$lastVisible;

    @Override
    public boolean chunker$occludes(NearTerrain.Visibility visibility, long frame) {
        if (!isBuilt() || isDisposed()
            || (getVisualsServiceFlags() & BLOCK_GEOMETRY) == 0
            || !visibility.isSectionVisible(getChunkX(), getChunkY(), getChunkZ())) {
            chunker$lastVisible = 0;
            return false;
        }
        // Wait until a section has been visible for two consecutive frames before hiding the LOD, since newly uploaded
        // meshes can miss the first draw list.
        boolean stable = chunker$lastVisible != 0 && chunker$lastVisible == frame - 1;
        chunker$lastVisible = frame;
        return stable;
    }
}
