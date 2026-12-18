package cofre.touch;

/// Bedrock's touch rules as pure functions of plain facts, so they can be checked without Minecraft. `CofreTouch` reads the facts from the game and turns the answers into the player's own attack and use
/// key presses.
public final class TouchRules {
    private TouchRules() {}

    /// What's under the crosshair. FRAME is an item frame: an entity in Java but a block in Bedrock, so a tap uses it
    /// (put in or turn the item) and a hold knocks it out.
    public enum Target { NONE, BLOCK, ENTITY, FRAME }

    public enum Act { NONE, ATTACK, USE, ATTACK_HOLD, USE_HOLD }

    /// Item kinds (`CofreTouch.kind`): empty food drink bow crossbow trident shield spyglass horn brush spear sword
    /// pickaxe axe shovel hoe shears bucket fire bonemeal egg lead tag fish throw block other.
    /// `entityAction` is the Bedrock interact-button action for the entity (trade, ride, feed…), or null.
    /// `blockUse` is what using the block does (open, hand, sleep), or null when using it does nothing or the player
    /// sneaks with an item (Java then skips the block). `mainUsable`/`offUsable`: holding use does something now
    /// (eat when hungry, draw a bow with arrows…); an off-hand shield never counts, it rises with sneak instead.
    public record Facts(Target target, boolean living, String entityAction, String blockUse, String main, String off,
                        boolean mainUsable, boolean offUsable, boolean spectator) {}

    /// A quick tap on the world: hit a mob, otherwise use (place, open, press, throw).
    public static Act tap(Facts f) {
        if (f.spectator) return f.target == Target.ENTITY ? Act.ATTACK : Act.NONE;
        return f.target == Target.ENTITY ? Act.ATTACK : Act.USE;
    }

    /// A finger resting on the world. Bedrock: a long press does an entity's extra action (trade, ride, feed), an
    /// item that's used by holding is used (eat, drink, draw, block, look, toot, brush), otherwise it breaks or hits.
    public static Act hold(Facts f) {
        if (f.spectator) return Act.NONE;
        if (f.target == Target.ENTITY && f.entityAction != null) return Act.USE;
        if (f.mainUsable) return Act.USE_HOLD;
        if (f.target != Target.NONE) return Act.ATTACK_HOLD;
        if (f.offUsable) return Act.USE_HOLD;
        return Act.ATTACK_HOLD;
    }

    /// While attack is held on a living mob, hit again once the attack cooldown is full (Java only hits per click).
    public static boolean repeatAttack(Target target, boolean living, float attackStrength) {
        return target == Target.ENTITY && living && attackStrength >= 1f;
    }

    /// Bedrock raises a shield while sneaking. Only with a shield in hand and nothing in the main hand that use would
    /// do something else with (strip a log, place a block, eat).
    public static boolean raiseShield(boolean touch, boolean sneaking, boolean riding, boolean busy, String main,
                                      String off) {
        if (!touch || !sneaking || riding || busy) return false;
        return main.equals("shield") || off.equals("shield") && (main.equals("empty") || main.equals("sword"));
    }

    public static String attackIcon(Facts f) {
        if (f.spectator) return "none";
        if (f.target == Target.BLOCK) {
            return switch (f.main) {
                case "pickaxe", "axe", "shovel", "hoe", "shears" -> f.main;
                default -> "pickaxe";
            };
        }
        return "sword";
    }

    public static String useIcon(Facts f) {
        if (f.spectator) return "none";
        if (f.target == Target.ENTITY && f.entityAction != null) return actionIcon(f.entityAction);
        if (f.target == Target.FRAME) return "hand";
        if (f.target == Target.BLOCK && f.blockUse != null) return f.blockUse;
        String icon = itemIcon(f.target, f.main, f.mainUsable);
        if (icon == null) icon = itemIcon(f.target, f.off, f.offUsable);
        return icon == null ? "use" : icon;
    }

    /// The interact chip above the hotbar (Bedrock's contextual button): the entity's extra action, if any.
    public static String hint(Facts f) {
        return f.target == Target.ENTITY && !f.spectator ? f.entityAction : null;
    }

    static String actionIcon(String action) {
        return switch (action) {
            case "trade", "barter" -> "trade";
            case "ride", "board", "saddle" -> "ride";
            case "feed" -> "feed";
            case "leash", "unleash" -> "lead";
            case "name" -> "tag";
            case "shear" -> "shears";
            case "milk" -> "bucket";
            case "ignite" -> "fire";
            case "brush" -> "brush";
            default -> "hand";
        };
    }

    /// What using this item does here, or null when it does nothing.
    static String itemIcon(Target target, String kind, boolean usable) {
        if (target == Target.BLOCK) {
            switch (kind) {
                case "block": return "place";
                case "bucket", "fire", "bonemeal", "egg", "lead": return kind;
                default: break;
            }
        }
        if (usable) {
            return switch (kind) {
                case "food" -> "eat";
                case "shield", "bow", "crossbow", "trident", "spyglass", "horn", "brush", "spear", "drink" -> kind;
                default -> null;
            };
        }
        return kind.equals("throw") || kind.equals("fish") ? kind : null;
    }
}
