package org.eu.hanana.reimu.glgwbackend;

import org.eu.hanana.reimu.app.mod.webui.event.WebUiCreatedEvent;
import org.eu.hanana.reimu.glgwbackend.handler.*;
import org.eu.hanana.reimu.hnnapp.ModLoader;
import org.eu.hanana.reimu.hnnapp.mods.Event;
import org.eu.hanana.reimu.hnnapp.mods.ModEntry;
import org.eu.hanana.reimu.hnnapp.mods.events.PostInitModsEvent;

import static org.eu.hanana.reimu.glgwbackend.Main.MOD_ID;

@ModEntry(id = MOD_ID, name = "商品预定系统")
public class Main {
    public static final String MOD_ID = "glgw_book";
    public Main(){
        ModLoader.getLoader().regEventBuses(this);
    }
    @Event
    public void onInit(PostInitModsEvent event){
        ModLoader.getLoader().regCfgCore(MOD_ID,new ConfigCore());
    }
    @Event
    public void onWebUiCreated(WebUiCreatedEvent event){
        var wui = event.getWebui();
        wui.addEventCallback(new WebuiEventCallback());
        wui.addSessionFreeRule("^/data/eshop/.*$");
        wui.handlers.add(new ItemListHandler());
        wui.handlers.add(new ShopInfoHandler());
        wui.handlers.add(new ItemSubmitHandler());
        wui.handlers.add(new ItemSavedHandler());
        wui.handlers.add(new ItemTotalHandler());
        wui.handlers.add(new GlgwProfileHandler());
        wui.handlers.add(new CaptchaHandler());
        wui.handlers.add(new RegisterHandler());
        wui.handlers.add(new PayCreateHandler());
        wui.handlers.add(new PayStatusHandler());
        wui.handlers.add(new PayNotifyHandler());
        wui.handlers.add(new PayReturnHandler());
    }
}
