package org.eu.hanana.reimu.glgwbackend;

import org.eu.hanana.reimu.app.mod.webui.config.HasName;
import org.eu.hanana.reimu.hnnapp.mods.CfgCoreBase;

public class ConfigCore extends CfgCoreBase {
    @Override
    public void init() {
        addCfgClass(Config.class);
    }

    /**
     * 在后台「高级预定系统设置」里编辑。
     *
     * <p>私钥和平台公钥只在服务端使用，前端任何接口都不会返回这些字段。</p>
     */
    @HasName("高级预定系统设置")
    public static class Config {
        @HasName("易支付网关根地址")
        public static String pay_gateway = "https://www.ezfp.cn";

        @HasName("易支付商户号 PID")
        public static String pay_pid = "";

        @HasName("商户私钥（RSA 私钥 PEM，支持 PKCS#8 / PKCS#1）")
        public static String pay_private_key = "";

        @HasName("易支付平台公钥（RSA 公钥 PEM）")
        public static String pay_public_key = "";

        @HasName("支付方式（留空使用平台收银台）")
        public static String pay_type = "";

        @HasName("异步通知地址 notify_url")
        public static String pay_notify_url = "https://5160.hanana2.link:2053/data/eshop/pay_notify";

        @HasName("同步跳转地址 return_url")
        public static String pay_return_url = "https://5160.hanana2.link:2053/data/eshop/pay_return";

        @HasName("支付结果页面地址（静态页）")
        public static String pay_result_url = "https://hanana2.link/glgw/pay_return.html";
    }
}
