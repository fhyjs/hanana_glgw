package org.eu.hanana.reimu.glgwbackend.handler;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import org.eu.hanana.reimu.app.mod.webui.Util;
import org.eu.hanana.reimu.webui.handler.AbstractEasyPathHandler;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.netty.http.server.HttpServerRequest;
import reactor.netty.http.server.HttpServerResponse;

import java.sql.SQLException;

public class ItemSubmitHandler extends AbstractEasyPathHandler {
    @Override
    public Publisher<Void> process(HttpServerRequest httpServerRequest, HttpServerResponse httpServerResponse) {
        return Util.autoContentType(httpServerResponse).sendString(Mono.create(stringMonoSink -> {
            String shop_id = Util.getQueryParam(httpServerRequest.uri(), "sid");
            String username = Util.getQueryParam(httpServerRequest.uri(), "username");
            var items = JsonParser.parseString(Util.getQueryParam(httpServerRequest.uri(), "list")).getAsJsonArray();
            try {
                webUi.getDatabaseConfig().getDatabase().query("DELETE FROM glgw_saved_item_list WHERE `glgw_saved_item_list`.`username` = ? AND `glgw_saved_item_list`.`shop_entry` = ?;", username, shop_id);
                var list_entry = webUi.getDatabaseConfig().getDatabase().query("SELECT * FROM `glgw_shop_list` WHERE entry = ?;", shop_id).get(0).getAsJsonObject().get("list_entry").getAsString();
                var list = webUi.getDatabaseConfig().getDatabase().query("SELECT * FROM `glgw_item_list` WHERE entry = ?;", list_entry);
                for (JsonElement item : items) {
                    boolean flag = false;
                    for (JsonElement jsonElement : list) {
                        if (jsonElement.getAsJsonObject().get("id").getAsInt()==(item.getAsInt())) {
                            flag = true;
                            break;
                        }
                    }
                    if (!flag) {
                        stringMonoSink.error(new Throwable("物品不存在"));
                    }
                }
                for (JsonElement item : items) {
                    webUi.getDatabaseConfig().getDatabase().query("INSERT INTO `glgw_saved_item_list` (`id`, `username`, `shop_entry`, `item_id`) VALUES (NULL, ?, ?, ?)",username, shop_id,item.getAsInt());
                }
                stringMonoSink.success("{}");
            } catch (SQLException e) {
                throw new RuntimeException(e);
            }
        }));
    }

    @Override
    protected String getPath() {
        return "/data/eshop/submit.json";
    }
}
