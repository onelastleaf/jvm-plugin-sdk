package org.onelastleaf.plugin.sdk.kotlin

import kotlin.test.Test
import kotlin.test.assertEquals

class PluginDslTest {
    @Test fun createsStringResults() {
        assertEquals("value", stringResult("value").result().stringValue)
    }
}
