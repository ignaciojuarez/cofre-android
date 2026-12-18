package cofre.touch.mixin;

import cofre.touch.CofreTouch;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Inject(method = "handleKeybinds", at = @At("HEAD"))
    private void cofre$gestures(CallbackInfo ci) {
        CofreTouch.handle((Minecraft) (Object) this);
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void cofre$publish(CallbackInfo ci) {
        CofreTouch.publish((Minecraft) (Object) this);
    }
}
