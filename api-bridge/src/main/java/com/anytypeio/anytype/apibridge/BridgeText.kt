package com.anytypeio.anytype.apibridge

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.anytypeio.anytype.localization.R as Loc

/**
 * [parts] on one line, joined with the localized separator (" · " in English); null parts are
 * left out. Translators own the separator, so the line reads right in every language.
 */
@Composable
internal fun joinParts(vararg parts: String?): String =
    parts.filterNotNull().joinToString(stringResource(Loc.string.api_bridge_separator))
