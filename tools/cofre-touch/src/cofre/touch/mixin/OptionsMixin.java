package cofre.touch.mixin;

import cofre.touch.CofreTouch;
import java.util.Arrays;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/// Adds Cofre's gesture keys to Controls before options.txt is read, so a rebinding persists.
@Mixin(Options.class)
public abstract class OptionsMixin {
    @Shadow @Final @Mutable public KeyMapping[] keyMappings;

    @Inject(method = "load", at = @At("HEAD"))
    private void cofre$addTap(CallbackInfo ci) {
        if (Arrays.asList(keyMappings).contains(CofreTouch.TAP)) return;
        KeyMapping[] all = Arrays.copyOf(keyMappings, keyMappings.length + CofreTouch.ALL.length);
        System.arraycopy(CofreTouch.ALL, 0, all, keyMappings.length, CofreTouch.ALL.length);
        keyMappings = all;
        System.out.println("[CofreTouch] ready tap=" + CofreTouch.TAP.saveString() + " hold=" + CofreTouch.HOLD.saveString()
            + " attack=" + CofreTouch.ATTACK.saveString() + " use=" + CofreTouch.USE.saveString());
    }
}
