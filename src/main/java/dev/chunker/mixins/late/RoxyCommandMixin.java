package dev.chunker.mixins.late;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

@Pseudo
@Mixin(targets = "net.rasanovum.roxy.legacy.RoxyProbeCommand", remap = false)
public abstract class RoxyCommandMixin {

    @ModifyConstant(
        method = { "getCommandUsage", "func_71518_a" },
        constant = @Constant(
            stringValue = "/roxy status | report | on | off | hud | distance <8-128> | reload | probe"),
        require = 0)
    private String chunker$usage(String value) {
        return value.replace("8-128", "8-256");
    }
}
