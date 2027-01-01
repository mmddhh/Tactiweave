package cc.sighs.dndturn.platform.client.ui;

import static cc.sighs.dndturn.platform.client.ui.CharacterUi.*;

import cc.sighs.dndturn.domain.character.Ability;
import cc.sighs.dndturn.domain.character.AbilityScores;
import cc.sighs.dndturn.platform.network.CharacterProtocol;
import com.google.gson.Gson;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Preview one +2 or two distinct +1 choices against the scores supplied with this page. */
public final class CharacterAsiScreen extends CharacterChoiceScreen {
    private static final String PAGE = "dndturn/asi.html";
    private record Offer(int pending, Map<String, Integer> abilities) {}
    private record Card(int score, Element button, Element before, Element after) {
        int preview(int count) { return score + 2 / count; }
    }
    private final String json;
    private final List<Ability> picks = new ArrayList<>(2);
    private final Map<Ability, Card> cards = new EnumMap<>(Ability.class);
    private int required = 1;
    private int pendingImprovements;

    public CharacterAsiScreen(CharacterProtocol.Page page, String json) {
        super(PAGE, page);
        this.json = json;
    }

    public static void receiveOpen(CharacterProtocol.AsiOpen payload, IPayloadContext context) {
        cc.sighs.dndturn.platform.client.ClientSession.enqueue(context, () -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player != null && minecraft.level != null) {
                minecraft.setScreen(new CharacterAsiScreen(payload.page(), payload.json()));
            }
        });
    }

    @Override
    void bind(Document document) {
        var offer = new Gson().fromJson(json, Offer.class);
        if (offer == null || offer.pending() <= 0 || offer.abilities() == null)
            throw new IllegalArgumentException("missing ability improvements");
        for (Ability ability : Ability.values()) {
            Integer score = offer.abilities().get(ability.id());
            if (score == null || score < AbilityScores.MIN_SCORE || score > AbilityScores.MAX_SCORE)
                throw new IllegalArgumentException("invalid ability score");
        }
        pendingImprovements = offer.pending();
        Element list = document.getElementById("ability-list");
        cards.clear();
        clear(list);
        for (Ability ability : Ability.values()) {
            Element card = button(list, "choice-card", "", () -> toggle(document, ability));
            node(card, "span", "card-title", tr("ability.dndclasses." + ability.id()));
            Element preview = node(card, "span", "card-sub", "");
            cards.put(ability, new Card(offer.abilities().get(ability.id()), card,
                node(preview, "span", "card-current", ""), node(preview, "span", "card-next", "")));
        }
        document.getElementById("mode-plus2").addEventListener("click", event -> mode(document, 1));
        document.getElementById("mode-plus1").addEventListener("click", event -> mode(document, 2));
        document.getElementById("asi-confirm").addEventListener("click", event -> {
            if (picks.size() == required) submit(new CharacterProtocol.Improve(picks));
        });
        render(document);
    }

    private void mode(Document document, int count) {
        if (required == count) return;
        required = count;
        picks.clear();
        render(document);
    }

    private void toggle(Document document, Ability ability) {
        if (cards.get(ability).preview(required) > 20) return;
        if (!picks.remove(ability)) {
            if (picks.size() == required) picks.removeFirst();
            picks.add(ability);
        }
        render(document);
    }

    private void render(Document document) {
        document.getElementById("mode-plus2").setAttribute("class", required == 1 ? "mode-btn active" : "mode-btn");
        document.getElementById("mode-plus1").setAttribute("class", required == 2 ? "mode-btn active" : "mode-btn");
        cards.forEach((ability, card) -> {
            boolean selected = picks.contains(ability);
            int next = card.preview(required);
            card.button().setAttribute("class", selected ? "choice-card active" : "choice-card");
            card.button().setAttribute("aria-pressed", Boolean.toString(selected));
            disabled(card.button(), next > 20);
            text(card.before(), card.score() + (next > 20 ? "　/　20" : "　→　"));
            text(card.after(), next > 20 ? "" : Integer.toString(next));
        });
        text(document.getElementById("asi-msg"), tr("screen.dndclasses.asi.pending") + " " + pendingImprovements
            + "　 ·　 " + picks.size() + " / " + required);
        disabled(document.getElementById("asi-confirm"), picks.size() != required);
    }
}
