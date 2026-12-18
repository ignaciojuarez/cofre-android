package cofre.touch.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/// The container panel's rect in GUI pixels, so Cofre can put its close button on the panel (Bedrock).
@Mixin(AbstractContainerScreen.class)
public interface ContainerScreenAccess {
    @Accessor("leftPos")
    int cofre$left();

    @Accessor("topPos")
    int cofre$top();

    @Accessor("imageWidth")
    int cofre$width();

    @Accessor("imageHeight")
    int cofre$height();
}
