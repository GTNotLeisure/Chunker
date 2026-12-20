package dev.chunker.mixins.late;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import dev.chunker.integration.ChunkIndex;
import dev.chunker.terrain.GenerationIndex;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

@Pseudo
@Mixin(targets = "com.mitchej123.hodgepodge.util.FastUtilLongHashMap", remap = false)
public abstract class ChunkIndexMixin implements GenerationIndex {

    @Shadow
    @Final
    protected Long2ObjectOpenHashMap<Object> map;

    @Override
    public void chunker$generating(boolean active) {
        if (map instanceof GenerationIndex index) index.chunker$generating(active);
    }

    @Redirect(
        method = "<init>",
        at = @At(value = "NEW", target = "it/unimi/dsi/fastutil/longs/Long2ObjectOpenHashMap"),
        require = 0)
    private Long2ObjectOpenHashMap<Object> chunker$index() {
        // Use ChunkIndex only for the server-thread chunk map (which uses spatial keys); off-thread maps keep the
        // original implementation.
        return "com.mitchej123.hodgepodge.util.ServerThreadLongHashMap".equals(getClass().getName()) ? new ChunkIndex()
            : new Long2ObjectOpenHashMap<>();
    }
}
