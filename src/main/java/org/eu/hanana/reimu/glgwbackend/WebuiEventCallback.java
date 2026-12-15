package org.eu.hanana.reimu.glgwbackend;

import lombok.SneakyThrows;
import org.eu.hanana.reimu.webui.core.EventCallback;
import org.eu.hanana.reimu.webui.core.config.DatabaseConfig;
import org.eu.hanana.reimu.webui.core.database.IDatabase;
import org.eu.hanana.reimu.webui.core.database.control.ColumnData;
import org.eu.hanana.reimu.webui.core.database.control.TableData;

public class WebuiEventCallback extends EventCallback {
    @SneakyThrows
    @Override
    public void onSetDatabaseConfig(DatabaseConfig databaseConfig) {
        try {
            super.onSetDatabaseConfig(databaseConfig);
            IDatabase db = databaseConfig.getDatabase();
            if (!db.hasTable("glgw_shop_list")) {
                db.createTableFromJson((new TableData("glgw_shop_list")).addColumns(new ColumnData[]{
                        (new ColumnData("id", "int")).setAutoIncrement(true).setNotNull(true).setPrimaryKey(true).setUnique(true),
                        (new ColumnData("name", "VARCHAR(255)")).setNotNull(true).setUnique(true),
                        (new ColumnData("info", "VARCHAR(500)")),
                        (new ColumnData("list_entry", "VARCHAR(255)").setNotNull(true).setUnique(true)),
                        (new ColumnData("entry", "VARCHAR(255)")).setNotNull(true).setUnique(true)}));
            }
            if (!db.hasTable("glgw_item_list")) {
                db.createTableFromJson((new TableData("glgw_item_list")).addColumns(new ColumnData[]{
                        (new ColumnData("id", "int")).setAutoIncrement(true).setNotNull(true).setPrimaryKey(true).setUnique(true),
                        (new ColumnData("name", "VARCHAR(500)")).setNotNull(true).setUnique(true),
                        (new ColumnData("price", "DOUBLE")),
                        (new ColumnData("entry", "VARCHAR(255)")).setNotNull(true)}));
            }
            if (!db.hasTable("glgw_saved_item_list")) {
                db.createTableFromJson((new TableData("glgw_saved_item_list")).addColumns(new ColumnData[]{
                        (new ColumnData("id", "int")).setAutoIncrement(true).setNotNull(true).setPrimaryKey(true).setUnique(true),
                        (new ColumnData("username", "VARCHAR(500)")).setNotNull(true),
                        (new ColumnData("shop_entry", "VARCHAR(255)")).setNotNull(true),
                        (new ColumnData("item_id", "int").setNotNull(true))}));
            }
            // 终端账户 -> glgw 昵称。createTableFromJson 生成的是 CREATE TABLE IF NOT EXISTS；
            // 直接调用，既幂等又避免 hasTable 和建表之间的竞态把启动流程打断。
            db.createTableFromJson((new TableData("glgw_user_profile")).addColumns(new ColumnData[]{
                    (new ColumnData("id", "int")).setAutoIncrement(true).setNotNull(true).setPrimaryKey(true).setUnique(true),
                    (new ColumnData("terminal_account", "VARCHAR(255)")).setNotNull(true).setUnique(true),
                    (new ColumnData("glgw_username", "VARCHAR(500)")).setNotNull(true)}));

        } catch (Throwable $ex) {
            throw $ex;
        }
    }
}
