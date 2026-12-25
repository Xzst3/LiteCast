/* SPDX-License-Identifier: GPL-3.0-only */
package io.github.litecast

import android.content.Context

/** Version provider used by the shared lyrics repository, without the modern app's activities. */
internal object LiteCast {
    fun versionName(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "0"
}
