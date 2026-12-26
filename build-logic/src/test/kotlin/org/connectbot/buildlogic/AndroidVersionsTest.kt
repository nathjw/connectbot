/*
 * ConnectBot: simple, powerful, open-source SSH client for Android
 * Copyright 2026 Kenny Root
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.connectbot.buildlogic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AndroidVersionsTest {
    @Test
    fun releaseCodesIncreaseAcrossBoundaries() {
        assertEquals(10_203_001, AndroidVersions.code("v1.2.3-rc.1"))
        assertEquals(10_203_998, AndroidVersions.code("v1.2.3-rc.998"))
        assertEquals(10_203_999, AndroidVersions.code("v1.2.3"))
        assertEquals(10_204_001, AndroidVersions.code("v1.2.4-rc.1"))
        assertEquals(2_099_999_999, AndroidVersions.code("v209.99.99"))
    }

    @Test
    fun rejectsAmbiguousTagsAndOverflows() {
        listOf("1.0.0", "v01.0.0", "v210.0.0", "v1.100.0", "v1.0.100", "v1.0.0-rc.0", "v1.0.0-rc.999", "v1.0.0-alpha").forEach {
            assertThrows(IllegalArgumentException::class.java) { AndroidVersions.code(it) }
        }
    }
}
