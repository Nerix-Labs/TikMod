package com.mts.tikmod.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mts.tikmod.Prefs
import com.mts.tikmod.R
import com.mts.tikmod.ui.theme.Neon
import com.mts.tikmod.utils.L
import com.mts.tikmod.utils.Scripts

/** Feed → filters: which writing systems captions may be in. Nothing picked = every language. */
@Composable
fun LanguageFilter() {
    val ctx = LocalContext.current
    var picked by remember {
        mutableStateOf(Prefs.string(ctx, Prefs.KEY_FEED_LANGS).split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet())
    }
    val names = mapOf(
        Scripts.HEBREW to L.t(R.string.lang_hebrew), Scripts.LATIN to L.t(R.string.lang_latin),
        Scripts.ARABIC to L.t(R.string.lang_arabic), Scripts.CYRILLIC to L.t(R.string.lang_cyrillic),
        Scripts.CJK to L.t(R.string.lang_cjk), Scripts.OTHER to L.t(R.string.lang_other)
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Translate, null, tint = Neon.Amber, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(L.t(R.string.feed_langs), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(if (picked.isEmpty()) L.t(R.string.feed_langs_all) else L.t(R.string.feed_langs_desc), fontSize = 13.sp, color = Subtle, lineHeight = 16.sp)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (s in Scripts.ALL) {
                val on = s in picked
                FilterChip(
                    selected = on,
                    onClick = {
                        picked = if (on) picked - s else picked + s
                        Prefs.setString(ctx, Prefs.KEY_FEED_LANGS, Scripts.ALL.filter { it in picked }.joinToString(","))
                    },
                    label = { Text(names[s] ?: s) },
                    leadingIcon = if (on) { { Icon(Icons.Rounded.Check, null, Modifier.size(16.dp)) } } else null,
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Neon.Amber.copy(alpha = 0.22f))
                )
            }
        }
    }
}
