@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.skye.orcahandy.app.cloud.BambuCloud
import dev.skye.orcahandy.core.log.LogWords
import dev.skye.orcahandy.core.log.OrcaLog

/**
 * The two ways to add a printer, wherever "Add a printer" is (the home list, the hub, Settings >
 * Printers): from the Bambu account, or on this network by IP address.
 */
@Composable
fun AddPrinterDialog(
    account: BambuCloud.Account,
    onSignIn: () -> Unit,
    onAddByIp: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppDialog(
        onDismissRequest = onDismiss,
        icon = if (rememberWindowShape().isShort) null else ({ Icon(OrcaIcons.Printer, contentDescription = null) }),
        title = { Text("Add a printer") },
        wide = true,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (account.phase) {
                    BambuCloud.Phase.UNAVAILABLE -> Unit
                    BambuCloud.Phase.SIGNED_IN -> AddWay(
                        OrcaIcons.Cloud,
                        "From your Bambu Lab account",
                        "Already in your list",
                        onClick = null,
                    )
                    else -> AddWay(
                        OrcaIcons.Cloud,
                        "From your Bambu Lab account",
                        "At home and away",
                        onClick = {
                            OrcaLog.i(LogWords.PRINTER, "add printer: chose the Bambu Lab account")
                            onDismiss()
                            onSignIn()
                        },
                    )
                }
                AddWay(
                    OrcaIcons.Wifi,
                    "On this network",
                    "Address, serial and access code from its screen",
                    onClick = {
                        OrcaLog.i(LogWords.PRINTER, "add printer: chose this network (by address)")
                        onDismiss()
                        onAddByIp()
                    },
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** One way to add a printer: a card to tap, or (with no [onClick]) a note of how it already works. */
@Composable
private fun AddWay(icon: ImageVector, title: String, body: String, onClick: (() -> Unit)?) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (onClick != null) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
            Box(
                Modifier
                    .size(36.dp)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** The quiet card at the end of the home list. */
@Composable
fun AddPrinterCard(onClick: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedCard(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.outlinedCardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(OrcaIcons.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text("Add a printer", style = MaterialTheme.typography.titleSmallEmphasized)
                Text(
                    "From your account or this network",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Sign out, asked first, the same wherever it is. */
@Composable
fun SignOutDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(OrcaIcons.Logout, contentDescription = null) },
        title = { Text("Sign out of Bambu Lab?") },
        text = { Text("Account printers leave; ones added by IP stay.") },
        confirmButton = {
            TextButton(
                onClick = {
                    OrcaLog.i(LogWords.PRINTER, "sign-out dialog: confirmed")
                    onConfirm()
                },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Sign out") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Stay signed in") } },
    )
}
