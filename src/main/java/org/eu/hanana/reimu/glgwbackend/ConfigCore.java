package org.eu.hanana.reimu.glgwbackend;

import org.eu.hanana.reimu.app.mod.webui.config.HasName;
import org.eu.hanana.reimu.hnnapp.mods.CfgCoreBase;

import java.util.Map;

public class ConfigCore extends CfgCoreBase {
    @Override
    public void init() {
        addCfgClass(Config.class);
    }
    @HasName("高级预定系统设置")
    public static class Config{

    }
}
