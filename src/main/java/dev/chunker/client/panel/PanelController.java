package dev.chunker.client.panel;

import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraftforge.client.ClientCommandHandler;

import org.lwjgl.input.Keyboard;

import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent.ClientTickEvent;
import cpw.mods.fml.common.gameevent.TickEvent.Phase;
import dev.chunker.client.ClientTerrain;
import dev.chunker.network.PanelNetwork;

public class PanelController extends CommandBase {

    private static PanelController instance;

    private final Minecraft game = Minecraft.getMinecraft();
    private final KeyBinding key = new KeyBinding("chunker.panel.key", Keyboard.KEY_NONE, "Chunker");
    private final ClientTerrain terrain;
    private boolean requested;

    private PanelController(ClientTerrain terrain) {
        this.terrain = terrain;
    }

    public static void initialize(ClientTerrain terrain) {
        instance = new PanelController(terrain);
        ClientRegistry.registerKeyBinding(instance.key);
        ClientCommandHandler.instance.registerCommand(instance);
        FMLCommonHandler.instance()
            .bus()
            .register(instance);
    }

    public static void open() {
        // Defer opening until the next client tick because GuiChat closes itself after running a client command.
        instance.requested = true;
    }

    public static void settingsSaved() {
        instance.terrain.reload();
        var game = instance.game;
        if (game.thePlayer != null && game.isIntegratedServerRunning()) PanelNetwork.reloadLocal();
    }

    @SubscribeEvent
    public void tick(ClientTickEvent event) {
        if (event.phase != Phase.END) return;
        if (key.isPressed() && game.currentScreen == null) requested = true;
        if (!requested) return;
        requested = false;
        if (game.thePlayer != null && game.theWorld != null && !(game.currentScreen instanceof PanelScreen)) {
            game.displayGuiScreen(new PanelScreen(terrain, game.thePlayer));
        }
    }

    @Override
    public String getCommandName() {
        return "chunkerpanel";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/chunkerpanel";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        return true;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        open();
    }
}
