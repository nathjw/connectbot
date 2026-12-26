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

object AndroidVersions {
    // Reserve 999 for the stable build so Android can upgrade from any RC.
    private val tagPattern = Regex("""v(0|[1-9][0-9]{0,2})[.](0|[1-9][0-9]?)[.](0|[1-9][0-9]?)(?:-rc[.]([1-9][0-9]{0,2}))?""")

    fun code(tag: String): Int {
        val match = requireNotNull(tagPattern.matchEntire(tag)) { "Expected vX.Y.Z or vX.Y.Z-rc.N" }
        val (major, minor, patch, rc) = match.destructured
        require(major.toInt() <= 209 && (rc.isEmpty() || rc.toInt() <= 998)) { "Version exceeds Android slot range" }
        return major.toInt() * 10_000_000 + minor.toInt() * 100_000 + patch.toInt() * 1_000 + (rc.toIntOrNull() ?: 999)
    }
}
