package org.eu.hanana.reimu.glgwbackend.handler;

import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PayCreateHandlerTest {

    @SuppressWarnings("unchecked")
    private static List<Integer> parse(String raw) throws Exception {
        Method method = PayCreateHandler.class.getDeclaredMethod("parseItemIds", String.class);
        method.setAccessible(true);
        return (List<Integer>) method.invoke(new PayCreateHandler(), raw);
    }

    @Test
    void parseItemIdsKeepsDuplicatesInInputOrder() throws Exception {
        assertEquals(List.of(6, 2, 6), parse("[6, 2, 6]"));
    }

    @Test
    void parseItemIdsAllowsTwoHundredEntriesButRejectsMore() throws Exception {
        StringBuilder allowed = new StringBuilder("[");
        for (int i = 0; i < 200; i++) {
            if (i > 0) allowed.append(',');
            allowed.append(1);
        }
        allowed.append(']');
        assertEquals(200, parse(allowed.toString()).size());

        StringBuilder rejected = new StringBuilder("[");
        for (int i = 0; i < 201; i++) {
            if (i > 0) rejected.append(',');
            rejected.append(1);
        }
        rejected.append(']');
        InvocationTargetException ex = assertThrows(InvocationTargetException.class,
                () -> parse(rejected.toString()));
        assertTrue(ex.getCause() instanceof IllegalArgumentException);
        assertEquals("商品数量过多", ex.getCause().getMessage());
    }
}
