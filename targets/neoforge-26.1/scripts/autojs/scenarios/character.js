var form = mc.screen.getLinkedDocument();
function choose(id, times) {
    for (var i = 0; i < (times || 1); i++) {
        var button = form.getElementById(id);
        if (!button || button.hasAttribute("disabled")) throw Error("creation choice unavailable: " + id);
        button.click();
    }
}
choose("race-human");
choose("subrace-standard_human");
choose("race-confirm");
choose("class-fighter");
choose("plus-str", 7);
choose("plus-dex", 6);
choose("plus-con", 7);
choose("plus-int", 2);
choose("btn-confirm");
choose("sheet-commit");
return String(mc.player.getUUID());
