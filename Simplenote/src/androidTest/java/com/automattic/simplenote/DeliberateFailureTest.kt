package com.automattic.simplenote

import org.junit.Assert.fail
import org.junit.Test

class DeliberateFailureTest {
    @Test
    fun failsOnPurposeSoThatCiHasATestToName() {
        fail("Temporary: CI has to name this test and print this message")
    }
}
