package cofre.touch;

import cofre.touch.TouchRules.Act;
import cofre.touch.TouchRules.Facts;
import cofre.touch.TouchRules.Target;
import cofre.touch.mixin.ContainerScreenAccess;
import cofre.touch.mixin.KeyMappingAccess;
import com.mojang.blaze3d.platform.InputConstants;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.gui.screens.inventory.BookEditScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Shearable;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.*;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/// Cofre's touch gestures, ported from Cofre for iOS. Cofre's overlay (runtime TouchOverlay.kt) sends raw gestures
/// as four keys nobody uses; the game, which knows the held item and what's under the crosshair, turns each into the
/// player's own attack and use presses by Bedrock's rules (`TouchRules`). It also tells Cofre what the action buttons
/// should show, as one UDP datagram to 127.0.0.1:47821 whenever that changes (and once a second, so Cofre knows the
/// mod is alive).
public final class CofreTouch {
    // Four keys nobody binds and phone keyboards don't have. Cofre's GameActivity sends them straight to its GLFW shim
    // (runtime/glfw-shim). The codes are read at run time, so javac doesn't inline the ones it compiled against.
    public static final KeyMapping TAP = key("key.cofre_touch.tap", "KEY_PAUSE");
    public static final KeyMapping HOLD = key("key.cofre_touch.hold", "KEY_SCROLLLOCK");
    public static final KeyMapping ATTACK = key("key.cofre_touch.attack", "KEY_INSERT");
    public static final KeyMapping USE = key("key.cofre_touch.use", "KEY_PRINTSCREEN");
    public static final KeyMapping[] ALL = {TAP, HOLD, ATTACK, USE};

    static final int PORT = 47821;

    private CofreTouch() {}

    private static KeyMapping key(String name, String field) {
        try {
            int code = InputConstants.class.getField(field).getInt(null);
            return new KeyMapping(name, code, KeyMapping.Category.GAMEPLAY);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cofre Touch: no " + field + " in this Minecraft", e);
        }
    }

    /// Which of the player's mappings each gesture key is holding down now (null: none).
    private static KeyMapping holdTarget, attackTarget, useTarget, shieldTarget;
    /// Cofre's overlay has sent a gesture this session: the player plays by touch, so sneak may raise a shield.
    private static boolean touchSeen;

    /// Runs on the client thread at the start of the keybind pass, so the clicks it adds count in the same tick.
    public static void handle(Minecraft mc) {
        LocalPlayer player = mc.player;
        boolean world = player != null && mc.gui.screen() == null && mc.gameMode != null;
        if (!world) {
            for (KeyMapping k : ALL) while (k.consumeClick()) {}
            holdTarget = release(holdTarget);
            attackTarget = release(attackTarget);
            useTarget = release(useTarget);
            shieldTarget = release(shieldTarget);
            return;
        }
        Facts f = facts(mc, player);
        boolean attackWasHeld = holdTarget == mc.options.keyAttack || attackTarget == mc.options.keyAttack;

        while (TAP.consumeClick()) {
            touchSeen = true;
            Act act = TouchRules.tap(f);
            log("tap", act, f);
            if (act == Act.ATTACK) click(mc.options.keyAttack);
            else if (act == Act.USE) click(mc.options.keyUse);
        }

        boolean holdClicked = consume(HOLD);
        if (holdTarget == null && (holdClicked || HOLD.isDown())) {
            touchSeen = true;
            Act act = TouchRules.hold(f);
            log("hold", act, f);
            switch (act) {
                case USE -> click(mc.options.keyUse);
                case USE_HOLD -> holdTarget = press(mc.options.keyUse);
                case ATTACK_HOLD -> holdTarget = press(mc.options.keyAttack);
                default -> {}
            }
            // A long press with no held action (one interact click) still owns the gesture until it lifts.
            if (holdTarget == null) holdTarget = HOLD;
        }
        if (holdTarget != null && !HOLD.isDown()) holdTarget = release(holdTarget);

        attackTarget = button(ATTACK, attackTarget, mc.options.keyAttack, f);
        useTarget = button(USE, useTarget, mc.options.keyUse, f);

        // Keep every held press down: closing a screen or losing focus re-reads the real keys and lifts them.
        for (KeyMapping k : new KeyMapping[] {holdTarget, attackTarget, useTarget}) {
            if (k != null && k != HOLD) k.setDown(true);
        }

        // Not in the tick the press starts: that press already clicked once.
        HitResult hit = mc.hitResult;
        if (attackWasHeld && (holdTarget == mc.options.keyAttack || attackTarget == mc.options.keyAttack)
            && TouchRules.repeatAttack(f.target(), f.living(), player.getAttackStrengthScale(0.5f))
            && !player.isUsingItem() && hit != null) {
            click(mc.options.keyAttack);
        }

        boolean busy = holdTarget != null || useTarget != null || attackTarget != null;
        boolean shield = TouchRules.raiseShield(touchSeen, player.isShiftKeyDown(), player.isPassenger(), busy,
            f.main(), f.off());
        if (shield && shieldTarget == null) shieldTarget = press(mc.options.keyUse);
        else if (shield) shieldTarget.setDown(true);
        else if (holdTarget == mc.options.keyUse || useTarget == mc.options.keyUse) shieldTarget = null;
        else shieldTarget = release(shieldTarget);
    }

    /// An action button: a down holds the player's mapping, a tap shorter than a tick still clicks it once.
    private static KeyMapping button(KeyMapping gesture, KeyMapping held, KeyMapping target, Facts f) {
        boolean clicked = consume(gesture);
        if (held == null && (clicked || gesture.isDown())) {
            touchSeen = true;
            log(gesture == ATTACK ? "attack button" : "use button", gesture.isDown() ? "PRESS" : "CLICK", f);
            if (gesture.isDown()) return press(target);
            click(target);
            return null;
        }
        if (held != null && !gesture.isDown()) return release(held);
        return held;
    }

    private static boolean consume(KeyMapping k) {
        boolean any = false;
        while (k.consumeClick()) any = true;
        return any;
    }

    private static void click(KeyMapping k) {
        KeyMapping.click(((KeyMappingAccess) k).cofre$key());
    }

    private static KeyMapping press(KeyMapping k) {
        click(k);
        k.setDown(true);
        return k;
    }

    private static KeyMapping release(KeyMapping k) {
        if (k != null && k != HOLD) k.setDown(false);
        return null;
    }

    private static int logged;

    private static void log(String gesture, Object act, Facts f) {
        // Enough to check a play session in latestlog.txt without flooding it.
        if (logged++ < 200) {
            System.out.println("[CofreTouch] " + gesture + " -> " + act + " target=" + f.target() + " main=" + f.main()
                + (f.entityAction() != null ? " action=" + f.entityAction() : ""));
        }
    }

    // MARK: Facts from the game

    static Facts facts(Minecraft mc, LocalPlayer p) {
        HitResult hit = mc.hitResult;
        Target target = Target.NONE;
        boolean living = false;
        String action = null, blockUse = null;
        ItemStack main = p.getMainHandItem(), off = p.getOffhandItem();
        if (hit instanceof EntityHitResult eh) {
            Entity e = eh.getEntity();
            target = e instanceof ItemFrame ? Target.FRAME : Target.ENTITY;
            living = e instanceof LivingEntity && !(e instanceof ArmorStand);
            action = entityAction(p, e, main);
        } else if (hit instanceof BlockHitResult bh && hit.getType() == HitResult.Type.BLOCK && mc.level != null) {
            target = Target.BLOCK;
            boolean skipsBlock = p.isSecondaryUseActive() && !(main.isEmpty() && off.isEmpty());
            if (!skipsBlock) blockUse = blockUse(mc, p, bh.getBlockPos());
        }
        String mainKind = kind(main), offKind = kind(off);
        boolean spectator = mc.gameMode.getPlayerMode() == GameType.SPECTATOR;
        return new Facts(target, living, action, blockUse, mainKind, offKind,
            usable(p, main, mainKind, target, false), usable(p, off, offKind, target, true), spectator);
    }

    static String kind(ItemStack s) {
        if (s.isEmpty()) return "empty";
        switch (s.getUseAnimation().name()) {
            case "EAT": return "food";
            case "DRINK": return "drink";
            case "BOW": return "bow";
            case "CROSSBOW": return "crossbow";
            case "TRIDENT": return "trident";
            case "BLOCK": return "shield";
            case "SPYGLASS": return "spyglass";
            case "TOOT_HORN": return "horn";
            case "BRUSH": return "brush";
            case "SPEAR": return "spear";
            default: break;
        }
        Item i = s.getItem();
        if (s.is(ItemTags.SWORDS) || s.is(ItemTags.SPEARS) || i == Items.MACE) return "sword";
        if (s.is(ItemTags.PICKAXES)) return "pickaxe";
        if (s.is(ItemTags.AXES)) return "axe";
        if (s.is(ItemTags.SHOVELS)) return "shovel";
        if (s.is(ItemTags.HOES)) return "hoe";
        if (i instanceof ShearsItem) return "shears";
        if (i instanceof BucketItem || i instanceof SolidBucketItem) return "bucket";
        if (i instanceof FlintAndSteelItem || i instanceof FireChargeItem) return "fire";
        if (i instanceof BoneMealItem) return "bonemeal";
        if (i instanceof SpawnEggItem) return "egg";
        if (i instanceof LeadItem) return "lead";
        if (i instanceof NameTagItem) return "tag";
        if (i instanceof FishingRodItem) return "fish";
        if (i instanceof SnowballItem || i instanceof EggItem || i instanceof EnderpearlItem
            || i instanceof ThrowablePotionItem || i instanceof ExperienceBottleItem || i instanceof WindChargeItem
            || i instanceof EnderEyeItem || i instanceof FireworkRocketItem) return "throw";
        if (i instanceof BlockItem || i instanceof HangingEntityItem || i instanceof ArmorStandItem
            || i instanceof BoatItem || i instanceof MinecartItem) return "block";
        return "other";
    }

    /// Holding use does something now.
    static boolean usable(Player p, ItemStack s, String kind, Target target, boolean offhand) {
        return switch (kind) {
            case "food", "drink" -> {
                FoodProperties food = s.get(DataComponents.FOOD);
                yield food == null || p.canEat(food.canAlwaysEat());
            }
            case "bow" -> p.hasInfiniteMaterials() || !p.getProjectile(s).isEmpty();
            case "crossbow" -> CrossbowItem.isCharged(s) || p.hasInfiniteMaterials() || !p.getProjectile(s).isEmpty();
            case "trident", "spyglass", "spear" -> true;
            case "shield" -> !offhand;
            case "horn" -> !p.getCooldowns().isOnCooldown(s);
            case "brush" -> target == Target.BLOCK;
            default -> false;
        };
    }

    /// The Bedrock interact-button action for this entity with this item, or null.
    static String entityAction(Player p, Entity e, ItemStack main) {
        if (p.getVehicle() == e || e.isSpectator()) return null;
        EntityType<?> type = e.getType();
        boolean baby = e instanceof LivingEntity l && l.isBaby();
        if (e instanceof Leashable l && l.isLeashed() && l.getLeashHolder() == p) return "unleash";
        if (main.is(Items.LEAD) && e instanceof Leashable l && l.canBeLeashed()) return "leash";
        if (main.is(Items.NAME_TAG) && main.has(DataComponents.CUSTOM_NAME) && e instanceof Mob) return "name";
        if (main.is(Items.SHEARS) && e instanceof Shearable s && s.readyForShearing()) return "shear";
        if (!baby && (main.is(Items.BUCKET) && (type == EntityTypes.COW || type == EntityTypes.MOOSHROOM
            || type == EntityTypes.GOAT) || main.is(Items.BOWL) && type == EntityTypes.MOOSHROOM)) return "milk";
        if (main.is(Items.FLINT_AND_STEEL) && type == EntityTypes.CREEPER) return "ignite";
        if (main.is(Items.BRUSH) && type == EntityTypes.ARMADILLO) return "brush";
        if (e instanceof Animal a && a.isFood(main)) return "feed";
        if (!baby && type == EntityTypes.PIGLIN && main.is(Items.GOLD_INGOT)) return "barter";
        if (e instanceof AbstractVillager && !baby) return "trade";
        if (e instanceof TamableAnimal t && t.isTame() && t.isOwnedBy(p)) return "sit";
        if (e instanceof AbstractHorse h && !baby) {
            return h.isTamed() && !h.isSaddled() && main.is(Items.SADDLE) ? "saddle" : "ride";
        }
        if ((type == EntityTypes.PIG || type == EntityTypes.STRIDER) && ((Mob) e).isSaddled()) return "ride";
        if (e instanceof AbstractBoat || type == EntityTypes.MINECART) return "board";
        if (e instanceof ArmorStand) return "equip";
        return null;
    }

    /// What using this block does with any item: open a screen, flip or press it, sleep.
    static String blockUse(Minecraft mc, Player p, BlockPos pos) {
        BlockState state = mc.level.getBlockState(pos);
        Block b = state.getBlock();
        if (b instanceof BedBlock) return "sleep";
        if (state.getMenuProvider(mc.level, pos) != null || b instanceof EnderChestBlock) return "open";
        if (b instanceof DoorBlock || b instanceof TrapDoorBlock || b instanceof FenceGateBlock
            || b instanceof ButtonBlock || b instanceof LeverBlock || b instanceof BellBlock || b instanceof NoteBlock
            || b instanceof RepeaterBlock || b instanceof ComparatorBlock || b instanceof DaylightDetectorBlock
            || b instanceof LecternBlock || b instanceof RespawnAnchorBlock
            || b instanceof CakeBlock && p.canEat(false)) return "hand";
        return null;
    }

    // MARK: State to Cofre

    private static DatagramSocket socket;
    private static InetAddress loopback;
    private static String lastSent = "";
    private static long lastSentAt;
    private static boolean announced;

    /// End of each client tick: send the state when it changes, and every second as a heartbeat.
    public static void publish(Minecraft mc) {
        String state = state(mc);
        long now = System.currentTimeMillis();
        if (state.equals(lastSent) && now - lastSentAt < 1000) return;
        lastSent = state;
        lastSentAt = now;
        try {
            if (socket == null) {
                socket = new DatagramSocket();
                loopback = InetAddress.getLoopbackAddress();
            }
            byte[] data = state.getBytes(StandardCharsets.UTF_8);
            socket.send(new DatagramPacket(data, data.length, loopback, PORT));
            if (!announced) {
                announced = true;
                System.out.println("[CofreTouch] state channel udp 127.0.0.1:" + PORT + " first=" + state);
            }
        } catch (Exception e) {
            if (!announced) {
                announced = true;
                System.out.println("[CofreTouch] state channel failed: " + e);
            }
        }
    }

    /// One line of key=value pairs (runtime TouchState.kt). Version 1.
    static String state(Minecraft mc) {
        LocalPlayer p = mc.player;
        String screen = screen(mc);
        if (p == null || mc.gameMode == null) return "v=1 g=none" + screen;
        Facts f = facts(mc, p);
        String target = switch (f.target()) {
            case NONE -> "none";
            case BLOCK -> "block";
            case ENTITY, FRAME -> "entity";
        };
        boolean interactable = f.entityAction() != null || f.blockUse() != null || f.target() == Target.FRAME;
        String hint = TouchRules.hint(f);
        return "v=1 t=" + target + " i=" + (interactable ? 1 : 0) + " m=" + f.main() + " o=" + f.off()
            + " e=" + (p.canEat(false) ? 1 : 0) + " g=" + mc.gameMode.getPlayerMode().getName()
            + " a=" + TouchRules.attackIcon(f) + " u=" + TouchRules.useIcon(f) + " h=" + (hint == null ? "-" : hint)
            + " s=" + (mc.gui.screen() == null ? 0 : 1) + screen;
    }

    /// The open screen: kind, the container panel in GUI pixels, the GUI scale, and whether a text field has focus
    /// (Cofre shows its keyboard button only then, and puts its close button on the panel).
    static String screen(Minecraft mc) {
        Screen sc = mc.gui.screen();
        if (sc == null) return " k=none gs=" + mc.getWindow().getGuiScale(); // Android: the overlay's hotbar strip
        String kind = sc instanceof AbstractContainerScreen<?> ? "container"
            : sc instanceof ChatScreen ? "chat"
            : sc instanceof AbstractSignEditScreen ? "sign"
            : sc instanceof BookEditScreen ? "book"
            : "other";
        StringBuilder out = new StringBuilder(" k=").append(kind).append(" gs=").append(mc.getWindow().getGuiScale());
        if (sc instanceof AbstractContainerScreen<?> && sc instanceof ContainerScreenAccess panel) {
            // Creative tabs hang 28 GUI px above and below the panel; the close button must clear them.
            int tabs = sc instanceof CreativeModeInventoryScreen ? 28 : 0;
            out.append(" p=").append(panel.cofre$left()).append(',').append(panel.cofre$top() - tabs).append(',')
                .append(panel.cofre$width()).append(',').append(panel.cofre$height() + 2 * tabs);
        }
        boolean typing = kind.equals("chat") || kind.equals("sign") || typing(sc.getFocused());
        out.append(" tf=").append(typing ? 1 : 0);
        if (kind.equals("container") && SIDE_SEARCH) out.append(" xs=1");
        return out.toString();
    }

    /// JEI, EMI or REI is installed: container screens get a search box Cofre can't see focus on.
    static final boolean SIDE_SEARCH = present("mezz.jei.api.IModPlugin") || present("dev.emi.emi.api.EmiPlugin")
        || present("me.shedaniel.rei.api.client.plugins.REIClientPlugin");

    private static boolean present(String name) {
        try {
            Class.forName(name, false, CofreTouch.class.getClassLoader());
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /// Follows focus down nested containers to a text field that takes typing.
    static boolean typing(GuiEventListener focused) {
        for (int depth = 0; focused != null && depth < 8; depth++) {
            if (focused instanceof EditBox box) return box.canConsumeInput();
            if (focused instanceof MultiLineEditBox box) return box.isFocused();
            if (!(focused instanceof ContainerEventHandler c)) return false;
            focused = c.getFocused();
        }
        return false;
    }
}
