package dev.chunker.mixins.late;

import java.util.ArrayList;
import java.util.Collection;

import org.embeddedt.embeddium.impl.render.chunk.RenderSectionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import dev.chunker.Chunker;
import dev.chunker.client.NearTerrain;

@Pseudo
@Mixin(value = RenderSectionManager.class, remap = false)
public abstract class RenderSectionManagerMixin implements NearTerrain.Visibility {

    @Unique
    private final ArrayList<Object> chunker$occluders = new ArrayList<>();
    @Unique
    private long chunker$frame;
    @Unique
    private boolean chunker$useVisibilityOnly;

    @Inject(method = "getAllRenderSections", at = @At("RETURN"), cancellable = true)
    private void chunker$visibleSections(CallbackInfoReturnable<Collection<?>> result) {
        if (!NearTerrain.collecting()) return;
        chunker$occluders.clear();
        ++chunker$frame;
        if (!chunker$useVisibilityOnly) {
            try {
                chunker$collectDrawn();
            } catch (LinkageError error) {
                chunker$useVisibilityOnly = true;
                chunker$occluders.clear();
                Chunker.LOG.warn("Angelica draw lists unavailable. Using section visibility for Roxy.", error);
            }
        }
        if (chunker$useVisibilityOnly) for (var entry : result.getReturnValue()) chunker$consider(entry);
        result.setReturnValue(chunker$occluders);
    }

    @Unique
    private void chunker$collectDrawn() {
        // Only treat sections in this frame's draw lists as occluders, since asynchronous visibility checks can outpace
        // mesh uploads.
        var lists = ((RenderSectionManager) (Object) this).getRenderLists();
        if (lists == null) return;
        for (int region = 0; region < lists.getNumRegions(); region++) {
            var list = lists.getRegion(region);
            var indices = list.getSectionsWithGeometry();
            var owner = list.getRegion();
            for (int i = 0; i < list.getSectionsWithGeometryCount(); i++)
                chunker$consider(owner.getSection(indices[i] & 255));
        }
    }

    @Unique
    private void chunker$consider(Object entry) {
        if (entry instanceof NearTerrain.Section section && section.chunker$occludes(this, chunker$frame))
            chunker$occluders.add(entry);
    }
}
