/*
 * Copyright © 2026 Dezz
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

plugins {
    id("com.android.application") version "8.7.2" apply false
}

/**
 * The version has two spellings, both made here, once. The package's versionName is the bare version
 * (1.2.3); the git tag, and after it the APK file names, put a «v» before it (v1.2.3).
 */
val versionTagPrefix = "v"

/**
 * Version name comes from the `VERSION_NAME` environment variable, given either way (e.g. `v1.2.3` or
 * `1.2.3-beta` — CI hands over the tag), without the tag's «v». When not set, falls back to `1.0.0`.
 */
fun resolveVersionName(): String {
    val env = System.getenv("VERSION_NAME")
    if (!env.isNullOrBlank()) return env.removePrefix(versionTagPrefix)
    logger.warn("Environment variable `VERSION_NAME` is not set, using default version")
    return "1.0.0"
}

/**
 * versionCode is derived from versionName: MAJOR.MINOR.PATCH → MAJOR*10000 + MINOR*100 + PATCH.
 * Suffixes like `-beta` are stripped before parsing.
 */
fun resolveVersionCode(versionName: String): Int {
    val clean = versionName.replace(Regex("-.*$"), "")
    val parts = clean.split(".").map { it.toIntOrNull() ?: 0 }
    val major = parts.getOrNull(0) ?: 0
    val minor = parts.getOrNull(1) ?: 0
    val patch = parts.getOrNull(2) ?: 0
    return major * 10000 + minor * 100 + patch
}

val appVersionName: String = resolveVersionName()
val appVersionCode: Int = resolveVersionCode(appVersionName)

extra["appVersionName"] = appVersionName
extra["appVersionCode"] = appVersionCode
// The version as the git tag spells it, and so the APK file names.
extra["appVersionTag"] = versionTagPrefix + appVersionName

println("Building version: $appVersionName ($appVersionCode)")
