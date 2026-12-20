package dev.chunker.mixins.late;

import java.lang.reflect.Method;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.world.chunk.Chunk;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import cpw.mods.fml.common.gameevent.TickEvent.Phase;
import cpw.mods.fml.common.gameevent.TickEvent.RenderTickEvent;
import dev.chunker.Chunker;
import dev.chunker.client.ClientWorldIdentity;
import dev.chunker.client.NearTerrain;
import dev.chunker.client.RoxyCapture;
import dev.chunker.client.TerrainChunk;
import dev.chunker.client.TerrainSink;
import dev.chunker.client.TerrainWriter;
import dev.chunker.terrain.TerrainFrame;

@Pseudo
@Mixin(targets = "net.rasanovum.roxy.legacy.terrain.ModernTerrain", remap = false)
public abstract class ModernTerrainMixin implements TerrainSink {

    @Shadow
    private WorldClient world;
    @Shadow
    private Object runtime;
    @Shadow
    private Method ingest, ingestCapacity, registerBlock, registerBiome;
    @Shadow
    private int sections;
    @Shadow
    private long captureTimeThisFrame;
    @Unique
    private TerrainWriter chunker$writer;
    @Unique
    private boolean chunker$tickOnly;
    @Unique
    private long chunker$frameStart;

    @Shadow
    private void captureUntil(long deadline) throws Exception {
        throw new AssertionError();
    }

    @Shadow
    public static void chunkReceived(Chunk chunk) {
        throw new AssertionError();
    }

    @ModifyConstant(method = { "initialize", "setDistance" }, constant = @Constant(intValue = 128), require = 2)
    private int chunker$maximumDistance(int original) {
        return 256;
    }

    @ModifyConstant(
        method = "setDistance",
        constant = @Constant(stringValue = "Distance must be 8–128 chunks"),
        require = 0)
    private String chunker$distanceRange(String original) {
        return "Distance must be 8–256 chunks";
    }

    @ModifyConstant(method = "chunkReceived", constant = @Constant(intValue = 65535), require = 0)
    private static int chunker$captureMask(int original, Chunk chunk) {
        return chunk instanceof TerrainChunk detached ? detached.captureMask() : original;
    }

    @Inject(method = "renderTick", at = @At("HEAD"))
    private void chunker$continueCapture(RenderTickEvent event, CallbackInfo info) {
        if (event.phase != Phase.START || !RoxyCapture.subscribed() || runtime == null || chunker$tickOnly) return;
        long start = System.nanoTime();
        long interval = start - chunker$frameStart;
        chunker$frameStart = start;
        if (RoxyCapture.pending() == 0 || captureTimeThisFrame != 0) return;
        var client = Minecraft.getMinecraft();
        if (client.theWorld != world || client.thePlayer == null || client.isGamePaused()) return;
        // Spend part of the render frame on pending captures (up to Roxy's normal tick budget), scaling back after slow
        // frames.
        long budget = interval > 22_000_000L ? 2_000_000L : Math.min(6_000_000L, interval * 2 / 5);
        try {
            captureUntil(start + budget);
        } catch (Exception | LinkageError error) {
            chunker$tickOnly = true;
            Chunker.LOG.warn("Deferring Roxy capture to its normal client tick.", error);
        }
    }

    @Override
    public int pending() {
        return RoxyCapture.pending();
    }

    @Override
    public boolean submit(TerrainFrame frame) {
        if (pending() >= 32) return false;
        int mask = 0xFFFF;
        if (chunker$writer != null) {
            try {
                mask = chunker$writer.submit(frame);
                if (mask == TerrainWriter.BUSY) return false;
                sections += TerrainFrame.SECTIONS - Integer.bitCount(mask);
            } catch (Exception | LinkageError error) {
                Chunker.LOG.warn("Direct terrain ingestion unavailable. Using Roxy chunk capture.", error);
                chunker$writer = null;
            }
        }
        if (mask != 0) chunkReceived(new TerrainChunk(world, frame, mask));
        return true;
    }

    @Inject(method = "drawTerrain(FZ)V", at = @At("HEAD"))
    private void chunker$beginDraw(float partialTicks, boolean prepareOnly, CallbackInfo info) {
        if (!prepareOnly) NearTerrain.begin();
    }

    @Inject(method = "drawTerrain(FZ)V", at = @At("RETURN"))
    private void chunker$endDraw(float partialTicks, boolean prepareOnly, CallbackInfo info) {
        if (!prepareOnly) NearTerrain.end();
    }

    @Inject(
        method = "tick",
        at = @At(value = "INVOKE", target = "Lnet/rasanovum/roxy/legacy/terrain/ModernTerrain;start()V", ordinal = 0),
        cancellable = true)
    private void chunker$waitForWorld(CallbackInfo info) {
        if (!ClientWorldIdentity.ready()) info.cancel();
    }

    @ModifyArg(
        method = "start",
        at = @At(value = "INVOKE", target = "Ljava/util/UUID;nameUUIDFromBytes([B)Ljava/util/UUID;"),
        index = 0)
    private byte[] chunker$scopeCache(byte[] address) {
        return ClientWorldIdentity.scope(world, address);
    }

    @Inject(method = "start", at = @At("RETURN"))
    private void chunker$connect(CallbackInfo info) {
        if (world == null || runtime == null) return;
        chunker$writer = new TerrainWriter(
            runtime,
            ingest,
            ingestCapacity,
            registerBlock,
            registerBiome,
            !world.provider.hasNoSky);
        RoxyCapture.attach(world, this);
    }

    @Inject(method = "stop(Z)V", at = @At("HEAD"))
    private void chunker$disconnect(CallbackInfo info) {
        chunker$writer = null;
        chunker$tickOnly = false;
        chunker$frameStart = 0;
        RoxyCapture.detach();
    }
}
