package dev.chunker.client.dh;

import java.io.File;

import net.minecraft.client.multiplayer.WorldClient;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.override.levelHandling.IDhApiSaveStructure;
import com.seibel.distanthorizons.api.interfaces.world.IDhApiLevelWrapper;
import com.seibel.distanthorizons.core.level.IServerKeyedClientLevel;
import com.seibel.distanthorizons.coreapi.interfaces.dependencyInjection.IOverrideInjector;

import dev.chunker.Chunker;
import dev.chunker.client.ClientWorldIdentity;

public class DistantStorage implements IDhApiSaveStructure {

    private static final DistantStorage INSTANCE = new DistantStorage();
    private static boolean bound;

    private DistantStorage() {}

    public static void update(boolean supported) {
        if (!supported) {
            if (bound) DhApi.overrides.unbind(IDhApiSaveStructure.class, INSTANCE);
            bound = false;
            return;
        }
        if (!bound && DhApi.overrides.get(IDhApiSaveStructure.class) == null) {
            DhApi.overrides.bind(IDhApiSaveStructure.class, INSTANCE);
            bound = true;
        }
        ClientWorldIdentity.ready();
    }

    @Override
    public int getPriority() {
        return IOverrideInjector.MIN_NON_CORE_OVERRIDE_PRIORITY;
    }

    @Override
    public File overrideFilePath(File folder, IDhApiLevelWrapper wrapper) {
        if (wrapper instanceof IServerKeyedClientLevel || !(wrapper.getWrappedMcObject() instanceof WorldClient world))
            return null;
        var id = ClientWorldIdentity.identity(world);
        if (id == null) return null;
        Chunker.LOG.info("Distant Horizons cache for world {} in dimension {}", id, world.provider.dimensionId);
        return new File(folder.getParentFile(), "chunker-" + id + "-" + folder.getName());
    }
}
