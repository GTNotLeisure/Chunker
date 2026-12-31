package dev.chunker.mixins.late;

import java.util.Random;

import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import dev.chunker.integration.OreLayers;
import dev.chunker.server.ChunkAccess;
import gregtech.api.interfaces.IOreMaterial;
import gregtech.api.objects.XSTR;
import gregtech.common.WorldgenGTOreLayer;

@Pseudo
@Mixin(targets = "gregtech.common.WorldgenGTOreLayer$LayerGenerator", remap = false)
public abstract class OreLayerMixin {

    @Shadow
    @Final
    private WorldgenGTOreLayer this$0;
    @Shadow
    private World world;
    @Shadow
    private Random rng;
    @Shadow
    private int limitWestX, limitEastX, limitNorthZ, limitSouthZ;
    @Shadow
    private int veinWestX, veinEastX, veinNorthZ, veinSouthZ;
    @Shadow
    private int localDensity, level;
    @Shadow
    private boolean dryRun, placed;
    @Shadow
    private int[] placeCount;
    @Unique
    private boolean chunker$started;
    @Unique
    private OreLayers chunker$layers;

    @Shadow
    private boolean placeOre(int x, int y, int z, IOreMaterial material) {
        throw new AssertionError();
    }

    @Inject(method = "generateLayer(ZZZ)V", at = @At("HEAD"), cancellable = true, require = 0)
    private void chunker$layer(boolean secondary, boolean between, boolean primary, CallbackInfo callback) {
        if (dryRun || rng == null || rng.getClass() != XSTR.class) return;
        var random = (XSTR) rng;
        int flags = (primary ? 1 : 0) | (secondary ? 2 : 0) | (between ? 4 : 0);
        if (!chunker$started) {
            chunker$started = true;
            if (flags != 2 || this$0.getClass() != WorldgenGTOreLayer.class || !ChunkAccess.generatingIn(world)) return;
            var input = new OreLayers(
                limitWestX,
                limitEastX,
                limitNorthZ,
                limitSouthZ,
                veinWestX,
                veinEastX,
                veinNorthZ,
                veinSouthZ,
                localDensity,
                level,
                chunker$materials(),
                random.getSeed());
            if (input.start(world)) chunker$layers = input;
            return;
        }
        var input = chunker$layers;
        if (input == null || limitWestX != input.minX()
            || limitEastX != input.maxX()
            || limitNorthZ != input.minZ()
            || limitSouthZ != input.maxZ()
            || veinWestX != input.west()
            || veinEastX != input.east()
            || veinNorthZ != input.north()
            || veinSouthZ != input.south()
            || localDensity != input.density()
            || chunker$materials() != input.materials()) return;

        if (input.apply(world, random, random.getSeed(), level, flags, this::chunker$place)) {
            level++;
            callback.cancel();
        }
    }

    @Unique
    private int chunker$materials() {
        return (this$0.mPrimary == null ? 0 : 1) | (this$0.mSecondary == null ? 0 : 2)
            | (this$0.mBetween == null ? 0 : 4)
            | (this$0.mSporadic == null ? 0 : 8);
    }

    @Unique
    private void chunker$place(int x, int z, int slot) {
        var material = switch (slot) {
            case 0 -> this$0.mPrimary;
            case 1 -> this$0.mSecondary;
            case 2 -> this$0.mBetween;
            case 3 -> this$0.mSporadic;
            default -> throw new AssertionError(slot);
        };
        if (placeOre(x, level, z, material)) {
            placeCount[slot]++;
            placed = true;
        }
    }
}
