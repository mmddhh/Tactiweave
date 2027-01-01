package cc.sighs.dndturn.platform.client.ui;

import static cc.sighs.dndturn.platform.client.ui.CharacterUi.*;

import cc.sighs.dndturn.domain.character.Ability;
import cc.sighs.dndturn.domain.character.AbilityScores;
import cc.sighs.dndturn.domain.character.CharacterCreation.Choice;
import cc.sighs.dndturn.platform.network.CharacterProtocol;
import com.google.gson.Gson;
import com.sighs.apricityui.element.AUIItem;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Screen-local draft. The catalogue and point prices are supplied by CharacterOptions. */
public final class CharacterCreationScreen extends CharacterChoiceScreen {
    private static final String PAGE = "dndturn/class_creation.html";
    private record Catalogue(List<Profession> classes, List<Race> races, int budget, int minScore,
                             int maxScore, Map<Integer, Integer> costs) {}
    private record Profession(String key, String hitDie, List<String> saves, List<String> armor,
                              List<String> weapons, List<String> primaryAbilities, List<Kit> equipment,
                              Subclasses subclasses) {}
    private record Kit(List<String> items) {}
    private record Subclasses(int level, List<String> ids) {}
    private record Race(String key, int speed, String size, List<Ancestry> subraces) {}
    private record Ancestry(String key, List<Integer> bonuses, List<String> traits) {}

    private static final String CREATION = "screen.dndclasses.creation.";
    private static final String RACE = "screen.dndclasses.race.";
    private static final String[] TABS = {"overview", "levels", "subclass", "equipment"};

    private final String options;
    private Catalogue catalogue;
    private final List<Ability> picks = new ArrayList<>();
    private AbilityScores bought;
    private Race race;
    private Ancestry ancestry;
    private boolean confirmedRace, raceStep = true;
    private Profession profession;
    private String subclass = "";
    private int equipment;
    private String tab = TABS[0];
    private Choice review;
    private Document document;
    private final Map<Ability, ScoreRow> rows = new EnumMap<>(Ability.class);
    private Element spentText, bar, remainingText, caption;

    public CharacterCreationScreen(CharacterProtocol.Open payload) {
        super(PAGE, payload.page());
        options = payload.options();
    }

    public static void receiveOpen(CharacterProtocol.Open payload, IPayloadContext context) {
        cc.sighs.dndturn.platform.client.ClientSession.enqueue(context, () -> {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player == null || minecraft.level == null) return;
            minecraft.setScreen(new CharacterCreationScreen(payload));
        });
    }

    private void readCatalogue() {
        catalogue = new Gson().fromJson(options, Catalogue.class);
        if (catalogue == null || catalogue.budget() <= 0 || catalogue.minScore() < AbilityScores.MIN_SCORE
                || catalogue.maxScore() > AbilityScores.MAX_SCORE || catalogue.minScore() > catalogue.maxScore())
            throw new IllegalArgumentException("invalid creation catalogue");
        int low = catalogue.minScore();
        bought = new AbilityScores(low, low, low, low, low, low);
        // Only preview the first option. Confirmation is always explicit.
        if (!catalogue.races().isEmpty()) {
            race = catalogue.races().getFirst();
            selectAncestry(race.subraces().getFirst());
        }
    }

    @Override
    void bind(Document document) {
        this.document = document;
        if (catalogue == null) readCatalogue();
        for (String id : List.of("step-tabs", "col-left", "col-mid", "col-right", "grimoire-footer"))
            hidden(get(id), false);
        hidden(get("page-loading"), true);
        hidden(get("sheet-view"), true);
        var costs = get("cost-table");
        clear(costs);
        for (int i = catalogue.minScore(); i <= catalogue.maxScore(); i++)
            node(costs, "span", "rune", i + " → " + catalogue.costs().get(i));
        get("step-race").addEventListener("click", event -> showStep(true));
        get("step-class").addEventListener("click", event -> {
            if (confirmedRace) showStep(false);
            else text(get("race-msg"), tr(RACE + "required"));
        });
        get("race-confirm").addEventListener("click", event -> {
            if (ancestry == null || picks.contains(null)) return;
            confirmedRace = true;
            showStep(false);
        });
        get("btn-confirm").addEventListener("click", event -> openSummary());
        get("sheet-cancel").addEventListener("click", event -> closeSummary());
        get("sheet-commit").addEventListener("click", event -> {
            Choice choice = review;
            if (choice == null) return;
            closeSummary();
            submit(new CharacterProtocol.Create(choice));
        });
        closeSummary();
        buildScores();
        showStep(raceStep);
    }

    private Element get(String id) { return document.getElementById(id); }

    private void showStep(boolean raceStep) {
        this.raceStep = raceStep;
        for (String id : List.of("race-list", "race-detail", "race-footer")) hidden(get(id), !raceStep);
        for (String id : List.of("class-list", "detail-body", "creation-actions")) hidden(get(id), raceStep);
        get("step-race").setAttribute("class", active("step-tab", raceStep));
        get("step-class").setAttribute("class", active("step-tab", !raceStep));
        text(get("roster-title"), tr(raceStep ? RACE + "tab" : CREATION + "roster"));
        text(get("detail-header"), tr(raceStep ? RACE + "title" : CREATION + "detail_title"));
        get("detail-scroll").setScrollTop(0);
        if (raceStep) {
            raceList();
            raceDetails();
        } else {
            classList();
            classDetails();
        }
        abilities();
    }

    private static String active(String css, boolean active) { return active ? css + " active" : css; }
    private static String abilityName(Ability ability) { return tr("ability.dndclasses." + ability.id()); }
    private String raceName() { return tr("race.dndclasses." + race.key()); }
    private String ancestryName(Ancestry option) { return tr("race.dndclasses." + race.key() + "." + option.key()); }
    private String classInfo(String suffix) { return tr("class.dndclasses." + profession.key() + suffix); }
    private String equipmentName(int index) { return tr("equip.dndclasses." + profession.key() + "." + index); }

    private void selectAncestry(Ancestry option) {
        ancestry = option;
        confirmedRace = false;
        picks.clear();
        int count = option.bonuses().size();
        if (count == Ability.values().length) Collections.addAll(picks, Ability.values());
        else picks.addAll(Collections.nCopies(count, null));
    }

    private void raceList() {
        var list = get("race-list");
        clear(list);
        for (var option : catalogue.races()) {
            var row = button(list, active("race-item", option == race), "", () -> {
                if (option == race) return;
                race = option;
                selectAncestry(option.subraces().getFirst());
                showStep(true);
            });
            row.setAttribute("id", "race-" + option.key());
            seal(node(row, "span", "seal", ""), option.key());
            node(row, "span", "class-info", tr("race.dndclasses." + option.key()));
            node(row, "span", "class-en", option.speed() + " ft");
        }
    }

    private void raceDetails() {
        var body = get("race-detail");
        clear(body);
        boolean complete = ancestry != null && !picks.contains(null);
        disabled(get("race-confirm"), !complete);
        var msg = get("race-msg");
        msg.setAttribute("class", "confirm-msg");
        text(msg, complete ? "" : tr(RACE + "asi_incomplete"));
        if (race == null) {
            node(body, "div", "empty-state", tr(RACE + "select_race"));
            return;
        }
        hero(body, race.key(), raceName(), tr(RACE + "speed") + " " + race.speed() + " ft　·　"
                + tr("size.dndclasses." + race.size()));
        var variants = node(body, "div", "subrace-row", "");
        for (var variant : race.subraces()) {
            button(variants, active("subrace-btn", ancestry == variant), ancestryName(variant), () -> {
                if (variant == ancestry) return;
                selectAncestry(variant);
                raceDetails();
                abilities();
            }).setAttribute("id", "subrace-" + variant.key());
        }
        var pattern = ancestry.bonuses().stream().map(n -> "+" + n).collect(Collectors.joining(" / "));
        node(body, "div", "section-label", tr(RACE + "bonus_pattern") + " " + pattern);
        if (picks.size() < Ability.values().length) {
            node(body, "div", "card-sub", tr(RACE + "assign_hint"));
            for (int index = 0; index < picks.size(); index++) bonusRow(body, index);
        }
        var traits = node(body, "div", "trait-list", "");
        for (String trait : ancestry.traits()) node(traits, "span", "trait-chip", tr("trait.dndclasses." + trait));
    }

    private void bonusRow(Element body, int index) {
        var row = node(body, "div", "asi-row", "");
        node(row, "span", "rune", "+" + ancestry.bonuses().get(index));
        for (var ability : Ability.values()) {
            boolean used = picks.contains(ability) && picks.get(index) != ability;
            String css = used ? "asi-btn used" : active("asi-btn", picks.get(index) == ability);
            button(row, css, abilityName(ability), () -> {
                if (used) {
                    get("race-msg").setAttribute("class", "confirm-msg error");
                    text(get("race-msg"), tr(RACE + "duplicate"));
                    return;
                }
                if (picks.get(index) != ability) confirmedRace = false;
                picks.set(index, ability);
                raceDetails();
                abilities();
            });
        }
    }

    private void classList() {
        var list = get("class-list");
        clear(list);
        for (var option : catalogue.classes()) {
            var row = button(list, active("class-item", option == profession), "", () -> {
                if (option == profession) return;
                profession = option;
                equipment = 0;
                subclass = "";
                tab = option.subclasses().level() == 1 ? "subclass" : "overview";
                showStep(false);
            });
            row.setAttribute("id", "class-" + option.key());
            seal(node(row, "span", "seal", ""), option.key());
            var info = node(row, "span", "class-info", "");
            node(info, "span", "class-name", tr("class.dndclasses." + option.key()));
            node(info, "span", "class-en", tr("class.dndclasses." + option.key() + ".subtitle"));
            node(row, "span", "class-die", option.hitDie());
        }
    }

    private void classDetails() {
        var body = get("detail-body");
        clear(body);
        if (profession == null) {
            node(body, "div", "empty-state", tr(CREATION + "detail_empty"));
            return;
        }
        hero(body, profession.key(), classInfo(""), classInfo(".subtitle"));
        node(body, "p", "detail-desc", classInfo(".desc"));
        var grid = node(body, "div", "stat-grid", "");
        stat(grid, CREATION + "hit_die", profession.hitDie());
        stat(grid, CREATION + "primary", classInfo(".primary"));
        stat(grid, CREATION + "saves", saves());
        var tabs = node(body, "div", "tabs detail-tabs", "");
        for (String option : TABS) {
            button(tabs, active("tab", tab.equals(option)), tr(CREATION + "tab." + option), () -> {
                tab = option;
                classDetails();
            });
        }
        var pane = node(body, "div", "tab-pane", "");
        switch (tab) {
            case "overview" -> {
                proficiencies(pane, "armor_prof", profession.armor());
                proficiencies(pane, "weapon_prof", profession.weapons());
                CharacterFeatures.overview(pane, profession.key());
            }
            case "levels" -> CharacterFeatures.levels(pane, profession.key(), "");
            case "subclass" -> subclasses(pane);
            case "equipment" -> {
                node(pane, "div", "section-label", tr(CREATION + "choose_equipment"));
                for (int i = 0; i < profession.equipment().size(); i++) kit(pane, i);
            }
        }
    }

    private String saves() {
        return profession.saves().stream().map(id -> tr("ability.dndclasses." + id)).collect(Collectors.joining(" / "));
    }

    private static void proficiencies(Element pane, String label, List<String> names) {
        node(pane, "div", "section-label", tr(CREATION + label));
        var row = node(pane, "div", "rune-row", "");
        for (String name : names) node(row, "span", "rune", tr("prof.dndclasses." + name));
    }

    private static String subclassName(String id) {
        return tr("subclass.dndclasses." + Identifier.parse(id).getPath() + ".name");
    }

    private void subclasses(Element pane) {
        var choices = profession.subclasses();
        boolean selectable = choices.level() == 1;
        node(pane, "div", "subclass-hint", selectable ? tr(CREATION + "subclass_select")
                : tr(CREATION + "subclass_preview") + choices.level() + tr(CREATION + "subclass_preview_suffix"));
        var list = node(pane, "div", "subclass-list", "");
        String preview = subclass.isEmpty() ? choices.ids().getFirst() : subclass;
        for (String id : choices.ids()) {
            var css = active("subclass-tab", id.equals(preview)) + (selectable && id.equals(subclass) ? " chosen" : "");
            button(list, css, subclassName(id), () -> {
                subclass = id;
                classDetails();
                confirmState();
            });
        }
        node(pane, "div", "subclass-intro", subclassName(preview));
        CharacterFeatures.levels(pane, profession.key(), Identifier.parse(preview).getPath());
    }

    private void kit(Element pane, int index) {
        var row = node(pane, "div", active("equip-choice", equipment == index), "");
        row.addEventListener("click", event -> {
            equipment = index;
            classDetails();
        });
        node(row, "span", "equip-radio", "");
        var body = node(row, "div", "equip-body", "");
        node(body, "div", "equip-label", equipmentName(index));
        var items = node(body, "div", "item-row", "");
        for (var id : profession.equipment().get(index).items()) {
            var chip = node(items, "div", "item-chip", "");
            var icon = node(chip, "item", "", "");
            icon.setAttribute("interactive", "false");
            var stack = BuiltInRegistries.ITEM.getOptional(Identifier.parse(id)).map(ItemStack::new).orElse(ItemStack.EMPTY);
            if (icon instanceof AUIItem visual) visual.setIngredientStack(stack);
            node(chip, "span", "item-name", stack.isEmpty() ? id : stack.getHoverName().getString());
        }
    }

    private record ScoreRow(Element row, Element minus, Element score, Element plus, Element bonus, Element total) {}

    private void buildScores() {
        var body = get("ability-body");
        clear(body);
        rows.clear();
        var line = node(body, "div", "points-line", "");
        node(line, "span", "points-label", tr(CREATION + "points_spent"));
        spentText = node(line, "span", "points-value", "");
        bar = node(node(body, "div", "progress", ""), "div", "progress-bar", "");
        var costs = node(body, "div", "cost-row rune-row", "");
        remainingText = node(costs, "span", "rune", "");
        node(costs, "span", "rune", tr(CREATION + "points_range"));
        for (var ability : Ability.values()) {
            var row = node(body, "div", "ability-row", "");
            node(row, "span", "ability-name", abilityName(ability));
            var minus = button(row, "pip-btn", "−", () -> changeScore(ability, -1));
            minus.setAttribute("id", "minus-" + ability.id());
            var score = node(row, "span", "ability-score", "");
            var plus = button(row, "pip-btn", "+", () -> changeScore(ability, 1));
            plus.setAttribute("id", "plus-" + ability.id());
            rows.put(ability, new ScoreRow(row, minus, score, plus, node(row, "span", "ability-bonus", ""),
                    node(row, "span", "ability-total", "")));
        }
        caption = node(body, "div", "ability-caption", tr(CREATION + "ability_caption"));
    }

    private int remaining() {
        int left = catalogue.budget();
        for (var ability : Ability.values()) left -= catalogue.costs().get(bought.score(ability));
        return left;
    }

    private boolean canIncrease(int score, int left) {
        return score < catalogue.maxScore()
                && catalogue.costs().get(score + 1) - catalogue.costs().get(score) <= left;
    }

    private void changeScore(Ability ability, int delta) {
        int score = bought.score(ability);
        if (delta > 0 ? !canIncrease(score, remaining()) : score <= catalogue.minScore()) return;
        bought = bought.plus(ability, delta);
        abilities();
    }

    private int total(Ability ability) {
        int index = picks.indexOf(ability);
        return bought.score(ability) + (index < 0 ? 0 : ancestry.bonuses().get(index));
    }

    private void abilities() {
        int left = remaining(), spent = catalogue.budget() - left;
        text(spentText, spent + " / " + catalogue.budget());
        bar.setAttribute("style", "width: " + Math.round(100.0 * spent / catalogue.budget()) + "%");
        text(remainingText, tr(CREATION + "points_remaining") + left);
        hidden(caption, profession == null);
        rows.forEach((ability, row) -> {
            int score = bought.score(ability), total = total(ability);
            int modifier = Math.floorDiv(total - 10, 2);
            boolean primary = profession != null && profession.primaryAbilities().contains(ability.id());
            row.row().setAttribute("class", primary ? "ability-row primary" : "ability-row");
            disabled(row.minus(), score <= catalogue.minScore());
            disabled(row.plus(), !canIncrease(score, left));
            text(row.score(), Integer.toString(score));
            text(row.bonus(), total > score ? "+" + (total - score) : "");
            text(row.total(), total + " (" + (modifier >= 0 ? "+" : "") + modifier + ")");
        });
        String summary;
        if (raceStep && ancestry != null) summary = raceName() + "　·　" + ancestryName(ancestry);
        else if (profession == null) summary = tr(CREATION + "footer_no_class");
        else summary = tr(CREATION + "footer_selected") + classInfo("") + " (" + profession.hitDie() + ")　"
                + tr(CREATION + "footer_remaining") + left;
        text(get("footer-summary"), summary);
        confirmState();
    }

    private boolean confirmState() {
        String issue = "";
        if (raceStep || !confirmedRace) issue = RACE + "required";
        else if (profession == null) issue = CREATION + "msg_no_class";
        else if (profession.subclasses().level() == 1 && subclass.isEmpty()) issue = CREATION + "subclass_select";
        else if (remaining() != 0) issue = CREATION + "msg_budget";
        text(get("confirm-msg"), issue.isEmpty() ? "" : tr(issue));
        disabled(get("btn-confirm"), !issue.isEmpty());
        return issue.isEmpty();
    }

    private static void summaryLine(Element parent, String label, String value) {
        var row = node(parent, "div", "summary-line", "");
        node(row, "span", "summary-key", tr(label));
        node(row, "span", "summary-val", value);
    }

    private void openSummary() {
        if (!confirmState()) return;
        String chosen = profession.subclasses().level() == 1 ? subclass : "";
        review = new Choice(profession.key(), race.key(), ancestry.key(), chosen, bought, picks, equipment);
        var body = get("sheet-body");
        clear(body);
        summaryLine(body, RACE + "tab", ancestryName(ancestry));
        summaryLine(body, CREATION + "summary_class", classInfo("") + classInfo(".subtitle_inline"));
        summaryLine(body, CREATION + "hit_die", profession.hitDie());
        summaryLine(body, CREATION + "primary", classInfo(".primary"));
        summaryLine(body, CREATION + "saves", saves());
        if (!chosen.isEmpty()) summaryLine(body, CREATION + "summary_subclass", subclassName(chosen));
        node(body, "div", "summary-key summary-abilities-label", tr(CREATION + "abilities"));
        CharacterUi.abilities(body, this::total);
        summaryLine(body, CREATION + "summary_equipment", equipmentName(equipment));
        body.setScrollTop(0);
        get("sheet-overlay").setAttribute("class", "sheet-overlay open");
    }

    private void closeSummary() {
        review = null;
        get("sheet-overlay").setAttribute("class", "sheet-overlay");
    }
}
