var form = mc.screen.getLinkedDocument().getElementById("class-payload");
if (!form) throw Error("creation form missing");
form.setValue(JSON.stringify({race:"human", subrace:"standard_human", picks:["str","dex","con","int","wis","cha"],
    "class":"fighter", subclass:"", abilities:{str:15,dex:14,con:15,int:10,wis:8,cha:8}, kit:0}));
return String(mc.player.getUUID());
