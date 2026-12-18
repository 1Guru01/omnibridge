package app.omnibridge.android

import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun DeviceScreen(
    name: String, dark: Boolean, battery: Battery, link: LinkState, paired: Boolean, open: (Panel) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = colors.background,
        contentColor = colors.onSurface,
    ) {
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().height(62.dp).padding(start = 20.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(34.dp).background(
                        Brush.linearGradient(listOf(Color(0xFF887AFF), Color(0xFF4633CB))),
                        RoundedCornerShape(11.dp),
                    ),
                ) {
                    Image(painterResource(R.drawable.ic_foreground), null, Modifier.fillMaxSize().scale(1.35f))
                }
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.app_name), fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { open(Panel.Settings) }) {
                    Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings))
                }
            }
    
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.devices),
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-0.8).sp,
                        color = colors.onSurface,
                    )
                    Spacer(Modifier.weight(1f))
                    Surface(
                        onClick = { open(Panel.Privacy) },
                        shape = RoundedCornerShape(14.dp),
                        color = colors.surface,
                        border = BorderStroke(1.dp, colors.outlineVariant),
                        contentColor = colors.primary,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(painterResource(R.drawable.ic_shield), null, Modifier.size(15.dp))
                            Text(stringResource(R.string.privacy), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
    
                Text(
                    stringResource(R.string.dashboard_intro),
                    Modifier.padding(top = 2.dp, bottom = 16.dp),
                    fontSize = 14.sp,
                    color = colors.onSurfaceVariant,
                )
    
                SetupCard(name.isNotEmpty(), dark, link, paired, open)
    
                Row(
                    Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.device_status),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        stringResource(if (link.pc != null) R.string.connected else R.string.ready_count),
                        color = colors.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                }
    
                DeviceRow(
                    title = name.ifEmpty { stringResource(R.string.this_phone) },
                    subtitle = stringResource(R.string.platform, Build.VERSION.RELEASE),
                    detail = batteryLabel(battery),
                    isPhone = true,
                    dark = dark,
                    onClick = { open(Panel.Name) },
                )
                Spacer(Modifier.height(10.dp))
                DeviceRow(
                    title = link.pc ?: stringResource(R.string.pc),
                    subtitle = stringResource(if (paired) R.string.manage else R.string.guide),
                    badgeLabel = when {
                        link.pc != null -> R.string.connected
                        paired -> R.string.offline
                        link.active -> R.string.connecting
                        else -> R.string.unpaired
                    },
                    isPhone = false,
                    dark = dark,
                    onClick = { open(Panel.Pairing) },
                )
            }
        }
    }
}

@Composable
private fun SetupCard(named: Boolean, dark: Boolean, link: LinkState, paired: Boolean, open: (Panel) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val manage = paired || link.active
    val background = if (dark) {
        listOf(Color(0xFF353964), Color(0xFF262340))
    } else {
        listOf(Color(0xFFDCE1FF), Color(0xFFEFEDFF))
    }
    Column(
        Modifier.fillMaxWidth().background(Brush.linearGradient(background), RoundedCornerShape(25.dp))
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(when {
                        link.pc != null -> R.string.connected
                        manage -> R.string.pc
                        named -> R.string.named_title
                        else -> R.string.setup_title
                    }),
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    fontSize = 19.sp,
                    lineHeight = 23.sp,
                    letterSpacing = (-0.3).sp,
                )
                Text(
                    stringResource(when {
                        link.pc != null -> R.string.sharing_live
                        manage -> link.message
                        named -> R.string.named_message
                        else -> R.string.setup_message
                    }),
                    Modifier.padding(top = 6.dp),
                    color = colors.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
            Spacer(Modifier.width(8.dp))
            Image(
                painterResource(R.drawable.devices),
                contentDescription = null,
                modifier = Modifier.width(126.dp).height(104.dp).clip(RoundedCornerShape(16.dp)),
                contentScale = ContentScale.Crop,
            )
        }
        Button(
            onClick = { open(if (named || manage) Panel.Pairing else Panel.Name) },
            modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
            shape = RoundedCornerShape(15.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.primary,
                contentColor = colors.onPrimary,
            ),
        ) {
            Text(
                stringResource(when {
                    manage -> R.string.manage
                    named -> R.string.guide
                    else -> R.string.name_phone
                }),
                modifier = Modifier.padding(vertical = 5.dp),
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            )
            Spacer(Modifier.width(9.dp))
            Icon(painterResource(R.drawable.ic_arrow), null, Modifier.size(18.dp))
        }
    }
}

@Composable
private fun DeviceRow(
    title: String,
    subtitle: String,
    isPhone: Boolean,
    dark: Boolean,
    detail: String? = null,
    badgeLabel: Int = R.string.ready,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(19.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(
                role = Role.Button,
                onClickLabel = stringResource(if (isPhone) R.string.rename_phone else R.string.manage),
                onClick = onClick,
            ).padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(42.dp).background(
                    if (isPhone) colors.primaryContainer else colors.secondaryContainer,
                    RoundedCornerShape(14.dp),
                ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(if (isPhone) R.drawable.ic_phone else R.drawable.ic_monitor),
                    null, tint = if (isPhone) colors.primary else colors.secondary,
                )
            }
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 18.sp)
                if (detail != null) {
                    Text(detail, color = colors.primary, fontWeight = FontWeight.Medium,
                        fontSize = 13.sp, lineHeight = 19.sp)
                }
            }
            val readyColor = if (dark) Color(0xFF76E3BB) else Color(0xFF106F54)
            val badge = if (isPhone || badgeLabel == R.string.connected) readyColor else colors.onSurfaceVariant
            Text(
                stringResource(badgeLabel),
                Modifier.background(badge.copy(alpha = 0.1f), RoundedCornerShape(30.dp))
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                color = badge,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Icon(
                painterResource(if (isPhone) R.drawable.ic_edit else R.drawable.ic_chevron),
                null, Modifier.size(16.dp), tint = colors.onSurfaceVariant,
            )
        }
    }
}
