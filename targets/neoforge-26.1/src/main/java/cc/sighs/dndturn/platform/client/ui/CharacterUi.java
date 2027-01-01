package cc.sighs.dndturn.platform.client.ui;

import cc.sighs.dndturn.domain.character.Ability;
import com.sighs.apricityui.init.Element;
import java.util.function.ToIntFunction;
import net.minecraft.network.chat.Component;

/** Character pages use the native AUI DOM, including when no script engine is installed. */
final class CharacterUi {
    private CharacterUi() {}

    static String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }

    static Element node(Element parent, String tag, String css, String text) {
        var node = parent.document.createElement(tag);
        if (css != null && !css.isBlank()) node.setAttribute("class", css);
        if (text != null && !text.isEmpty()) text(node, text);
        return parent.appendChild(node);
    }

    static Element button(Element parent, String css, String label, Runnable click) {
        var button = node(parent, "button", css, label);
        button.setAttribute("type", "button");
        button.addEventListener("click", event -> {
            if (!button.hasAttribute("disabled")) click.run();
        });
        return button;
    }

    static void text(Element node, String text) { OverlayUi.text(node, text); }
    static void clear(Element node) { node.replaceChildren(); }
    static void hidden(Element node, boolean hidden) { node.getClassList().toggle("hidden", hidden); }
    static void disabled(Element node, boolean disabled) { node.toggleAttribute("disabled", disabled); }

    /** Only static vector paths enter markup. Server-supplied names and descriptions stay text nodes. */
    static void seal(Element parent, String id) {
        String path = switch (id.substring(id.indexOf(':') + 1)) {
            case "barbarian" -> "M12 3v18 M12 4l9 3 -1 6 -8 -2";
            case "bard" -> "M10 18V6L20 5V16 M10 18a3 3 0 1 1 -6 0a3 3 0 1 1 6 0 M20 16a3 3 0 1 1 -6 0a3 3 0 1 1 6 0";
            case "cleric" -> "M12 3v18 M6 9h12";
            case "druid" -> "M12 3L19 10 12 21 5 10Z M12 8V21";
            case "fighter" -> "M12 3V21 M7 11H17 M10 6L12 2 14 6Z";
            case "monk" -> "M9 10H15V19H9Z M9 6V10 M12 5V10 M15 6V10 M6 13H9";
            case "paladin" -> "M12 3L20 6V12L12 21 4 12V6Z M12 7V15 M8 10H16";
            case "ranger" -> "M5 19L19 5 M12 5H19V12 M5 13V19H11";
            case "rogue" -> "M12 3L15 10H9Z M12 10V18 M9 18H15";
            case "warlock" -> "M3 12Q12 2 21 12Q12 22 3 12Z M10 12a2 2 0 1 0 4 0a2 2 0 1 0 -4 0";
            case "wizard" -> "M12 3L18 16H6Z M4 16H20 M11 11H13";
            case "dwarf" -> "M3 6L8 4H16L21 6 18 18 12 22 6 18Z M5 11L12 8 19 11 M9 14L12 18 15 14";
            case "elf" -> "M5 18Q1 6 21 3Q20 22 5 18L3 21 M5 18L15 9 M10 13V9 M10 13H14";
            case "halfling" -> "M4 13a8 8 0 1 0 16 0a8 8 0 1 0 -16 0 M9 13a3 3 0 1 0 6 0a3 3 0 1 0 -6 0 M12 5V2 M4 13H1 M20 13H23";
            case "human" -> "M7 12a5 5 0 1 0 10 0a5 5 0 1 0 -10 0 M12 2V4 M2 12H4 M12 20V22 M20 12H22 M5 5L6 6 M18 18L19 19 M5 19L6 18 M18 6L19 5";
            case "dragonborn" -> "M3 3L9 8H15L21 3 18 14 12 21 6 14Z M7 11L10 13 M17 11L14 13 M12 15V17";
            case "gnome" -> "M4 16L9 6 18 2 15 8 20 16Z M7 16L12 22 17 16 M11 12H13";
            case "half_elf" -> "M10 4L3 12 10 20Z M14 4Q27 12 14 20Z";
            case "half_orc" -> "M3 5L8 13 12 15 16 13 21 5 20 16 12 21 4 16Z M9 6L12 10 15 6";
            case "tiefling" -> "M7 3Q-1 11 10 14L10 9 12 6 14 9 14 14Q25 11 17 3 M7 15L12 21 17 15";
            default -> "M12 2L14 10 22 12 14 14 12 22 10 14 2 12 10 10Z";
        };
        parent.setInnerHTML("<svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\""
            + " stroke-linecap=\"round\" stroke-linejoin=\"round\"><path d=\"" + path + "\"/></svg>");
    }

    static void hero(Element parent, String key, String title, String subtitle) {
        var hero = node(parent, "div", "detail-hero", "");
        seal(node(hero, "span", "seal seal-lg", ""), key);
        var heading = node(hero, "div", "", "");
        node(heading, "div", "detail-name", title);
        node(heading, "div", "detail-en", subtitle);
    }

    static void stat(Element parent, String label, String value) {
        var cell = node(parent, "div", "stat", "");
        node(cell, "div", "stat-label", tr(label));
        node(cell, "div", "stat-value", value);
    }

    static void abilities(Element parent, ToIntFunction<Ability> scores) {
        var grid = node(parent, "div", "summary-abilities", "");
        var order = Ability.values();
        for (int start = 0; start < order.length; start += 3) {
            var row = node(grid, "div", "summary-ability-row", "");
            for (int i = start; i < start + 3; i++) {
                Ability ability = order[i];
                int score = scores.applyAsInt(ability);
                int modifier = Math.floorDiv(score - 10, 2);
                var cell = node(row, "div", "summary-ability", "");
                node(cell, "div", "summary-ability-name", tr("ability.dndclasses." + ability.id()));
                node(cell, "div", "summary-ability-score", score + " (" + (modifier >= 0 ? "+" : "") + modifier + ")");
            }
        }
    }
}
