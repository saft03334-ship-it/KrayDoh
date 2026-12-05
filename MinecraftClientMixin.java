package com.example.areaminer.mixin;

import com.example.areaminer.AreaMiner;
import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {
    /**
     * Vanilla calls cancelBlockBreaking() every tick when the attack key is not held,
     * which would reset our survival-mode break progress. While the miner is running we
     * own block breaking, so skip vanilla's handling.
     */
    @Inject(method = "handleBlockBreaking", at = @At("HEAD"), cancellable = true)
    private void areaminer$skipVanillaBreaking(boolean breaking, CallbackInfo ci) {
        if (AreaMiner.isActive()) {
            ci.cancel();
        }
    }
}
