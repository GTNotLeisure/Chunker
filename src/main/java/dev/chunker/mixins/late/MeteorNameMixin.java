package dev.chunker.mixins.late;

import java.util.Locale;
import java.util.Locale.Category;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;

import dev.chunker.integration.MeteorRegionName;

@Pseudo
@Mixin(targets = "appeng.core.worlddata.MeteorDataNameEncoder", remap = false)
public abstract class MeteorNameMixin {

    @Shadow
    @Final
    private int bitScale;
    @Unique
    private final MeteorRegionName[] chunker$names = new MeteorRegionName[16];

    // AE2 revisits these filenames next tick. Formatting depends on the encoder and locale.
    @WrapMethod(method = "encode(III)Ljava/lang/String;", require = 0)
    private String chunker$regionName(int dimension, int chunkX, int chunkZ, Operation<String> encode) {
        int x = chunkX >> bitScale, z = chunkZ >> bitScale;
        int index = (x & 3) | (z & 3) << 2;
        var locale = Locale.getDefault(Category.FORMAT);
        var cached = chunker$names[index];
        if (cached != null && cached.matches(dimension, x, z, locale)) return cached.name();

        var name = encode.call(dimension, chunkX, chunkZ);
        if (locale.equals(Locale.getDefault(Category.FORMAT)))
            chunker$names[index] = new MeteorRegionName(dimension, x, z, locale, name);
        return name;
    }
}
