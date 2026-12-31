var id = runtime.encounterOf(player.getUUID());
var state = id ? runtime.state(id) : null;
var catalog = Java.loadClass("cc.sighs.dndturn.platform.server.character.CharacterContentService").current();
var cache = Java.loadClass("cc.sighs.dndturn.platform.server.character.EncounterContentCache").server();
var captured = id ? cache.find(id) : null;
return {catalog:String(catalog.revision()), bound:captured ? String(captured.content().revision()) : null, recovering:id ? runtime.lifecycle().recovering(id) : true, generation:String(runtime.generation()), actor:String(player.getUUID()), character:character(),
        encounter:id ? String(id) : null, round:state ? Number(state.round()) : null,
        current:state ? String(state.current()) : null, phase:state ? String(state.phase()) : null};
