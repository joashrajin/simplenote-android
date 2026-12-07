package com.automattic.simplenote

import org.junit.Assert.assertEquals
import org.junit.Test

class NoteListWidgetLightTest {
    @Test
    fun testKeyListWidgetIdsLightConstant() {
        assertEquals("key_list_widget_ids_light", NoteListWidgetLight.KEY_LIST_WIDGET_IDS_LIGHT)
    }
}
