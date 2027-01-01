package cc.sighs.dndturn.platform.client.ui;

import static cc.sighs.dndturn.platform.client.ui.CharacterUi.*;

import cc.sighs.dndturn.platform.network.CharacterProtocol;
import com.google.gson.Gson;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Selecting a subclass previews the choice. Only an explicit confirmation submits it. */
public final class CharacterSubclassScreen extends CharacterChoiceScreen {
    private static final String PAGE = "dndturn/subclass.html";
    private record Option(String id, String name) {}
    private record Offer(List<Option> options) {}
    private final String json;
    private final Map<Option, Element> cards = new HashMap<>();
    private Option selected;

    public CharacterSubclassScreen(CharacterProtocol.Page page, String json) {
        super(PAGE, page);
        this.json = json;
    }

    public static void receiveOpen(CharacterProtocol.SubclassOpen payload, IPayloadContext context) {
        cc.sighs.dndturn.platform.client.ClientSession.enqueue(context, () -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player != null && minecraft.level != null) {
                minecraft.setScreen(new CharacterSubclassScreen(payload.page(), payload.json()));
            }
        });
    }

    @Override
    void bind(Document document) {
        var offer = new Gson().fromJson(json, Offer.class);
        if (offer == null || offer.options() == null || offer.options().isEmpty())
            throw new IllegalArgumentException("missing subclass options");
        var ids = new HashSet<String>();
        for (Option option : offer.options()) {
            if (option == null || option.id() == null || option.id().isBlank() || option.id().length() > 128
                    || !ids.add(option.id()) || option.name() == null || option.name().isBlank())
                throw new IllegalArgumentException("invalid subclass option");
        }
        Element list = document.getElementById("subclass-list");
        cards.clear();
        clear(list);
        for (Option option : offer.options()) {
            Element card = button(list, "choice-card", "", () -> select(document, option));
            node(card, "span", "card-title", tr(option.name()));
            cards.put(option, card);
        }
        document.getElementById("subclass-confirm").addEventListener("click", event -> {
            if (selected != null) submit(new CharacterProtocol.Specialize(selected.id()));
        });
        select(document, selected);
    }

    private void select(Document document, Option choice) {
        selected = choice;
        cards.forEach((option, card) -> {
            boolean active = option.equals(choice);
            card.setAttribute("class", active ? "choice-card active" : "choice-card");
            card.setAttribute("aria-pressed", Boolean.toString(active));
        });
        text(document.getElementById("subclass-msg"), choice == null ? "" : tr(choice.name()));
        disabled(document.getElementById("subclass-confirm"), choice == null);
    }
}
