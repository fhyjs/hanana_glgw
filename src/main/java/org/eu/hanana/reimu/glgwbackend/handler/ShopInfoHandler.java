package org.eu.hanana.reimu.glgwbackend.handler;

import com.google.gson.JsonArray;
import org.eu.hanana.reimu.app.mod.webui.Util;
import org.eu.hanana.reimu.webui.handler.AbstractEasyPathHandler;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.sql.SQLException;

public class ShopInfoHandler extends AbstractEasyPathHandler {
    @Override
    public Publisher<Void> process(HttpServerRequest httpServerRequest, HttpServerResponse httpServerResponse) {
        return Util.autoContentType(httpServerResponse).sendString(Mono.create(stringMonoSink -> {
            String sid = Util.getQueryParam(httpServerRequest.uri(), "sid");
            try {
                JsonArray query = webUi.getDatabaseConfig().getDatabase().query("SELECT * FROM `glgw_shop_list` WHERE entry = ?;", sid);
                if(query.isEmpty()){
                    throw new IllegalArgumentException("商店不存在");
                }
                stringMonoSink.success(query.get(0).getAsJsonObject().toString());
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }));
    }

    @Override
    protected String getPath() {
        return "/data/eshop/shop_info.json";
    }
}
