package com.feastandfamine.fabric.mixin;

import com.feastandfamine.fabric.FeastAndFamineFabric;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

/** Server lifecycle without Fabric API (HungerBridge's hooks): start, tick, stop, /reload. */
@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin {

    @Unique
    private boolean feastandfamine$started = false;

    @Inject(method = "tickChildren", at = @At("HEAD"))
    private void feastandfamine$onTickChildrenStart(CallbackInfo ci) {
        if (!feastandfamine$started) {
            feastandfamine$started = true;
            FeastAndFamineFabric.onServerStarted((MinecraftServer) (Object) this);
        }
    }

    @Inject(method = "tickChildren", at = @At("TAIL"))
    private void feastandfamine$onTickChildrenEnd(CallbackInfo ci) {
        FeastAndFamineFabric.onServerTick();
    }

    @Inject(method = "stopServer", at = @At("HEAD"))
    private void feastandfamine$onStop(CallbackInfo ci) {
        FeastAndFamineFabric.onServerStopping();
    }

    /** The new commands are in use once the reload completes; a failed one keeps the old. */
    @Inject(method = "reloadResources", at = @At("RETURN"))
    private void feastandfamine$onReload(CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        MinecraftServer server = (MinecraftServer) (Object) this;
        cir.getReturnValue().thenRunAsync(() -> FeastAndFamineFabric.onServerReload(server), server);
    }
}
