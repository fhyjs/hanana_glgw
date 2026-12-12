package org.eu.hanana.reimu.glgwbackend.handler;

import com.google.gson.JsonArray;
import org.eu.hanana.reimu.app.mod.webui.Util;
import org.eu.hanana.reimu.webui.handler.AbstractEasyPathHandler;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.sql.SQLException;

public class ItemSavedHandler extends AbstractEasyPathHandler {
    @Override
    public Publisher<Void> process(HttpServerRequest httpServerRequest, HttpServerResponse httpServerResponse) {
        return Util.autoContentType(httpServerResponse).sendString(Mono.create(stringMonoSink -> {
            String shop_id = Util.getQueryParam(httpServerRequest.uri(), "sid");
            String username = Util.getQueryParam(httpServerRequest.uri(), "username");
            try {
                JsonArray query = webUi.getDatabaseConfig().getDatabase().query("SELECT * FROM `glgw_saved_item_list` WHERE `username` = ? AND `shop_entry` = ?", username, shop_id);
                stringMonoSink.success(query.toString());
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }));
    }

    @Override
    protected String getPath() {
        return "/data/eshop/user_saved.json";
    }
}
