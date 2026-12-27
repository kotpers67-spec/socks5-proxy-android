package com.socks5proxy.app.telemetry

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.filled.RateReview
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.socks5proxy.app.ui.screens.NeumorphicCard
import com.socks5proxy.app.ui.screens.NeumorphicSwitch
import com.socks5proxy.app.ui.theme.NeumorphismTheme

private fun openUrl(context: android.content.Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

@Composable
internal fun InstallTelemetrySettings(
    english: Boolean = false,
    primaryColor: Color = NeumorphismTheme.colors.textPrimary,
    secondaryColor: Color = NeumorphismTheme.colors.textMuted,
) {
    val status by InstallTelemetry.status.collectAsState()
    val colors = NeumorphismTheme.colors
    val context = LocalContext.current
    var showReviewDialog by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.Security, contentDescription = null, tint = colors.accent)
            Text(
                if (english) "Anonymous diagnostics" else "Анонимная диагностика",
                style = TextStyle(color = primaryColor, fontSize = 15.sp, fontWeight = FontWeight.Bold),
                modifier = Modifier.weight(1f)
            )
            NeumorphicSwitch(
                checked = status.enabled,
                enabled = status.host != null || status.enabled,
                onCheckedChange = { InstallTelemetry.setAllowed(it) }
            )
        }
        Text(
            if (english)
                "Enabled by default. Sends only app version, platform, random install/profile ID, coarse device specs, theme flag, launches and fixed error codes. No proxy credentials, VPN traffic, passwords or accounts. Turn off to stop immediately."
            else
                "Включена по умолчанию. Отправляются только версия, платформа, случайные ID установки/профиля, общие характеристики устройства, тема, запуски и фиксированные коды ошибок. Без адресов/паролей прокси, VPN-трафика и аккаунтов. Отключение мгновенно останавливает отправку.",
            style = TextStyle(color = secondaryColor, fontSize = 12.sp)
        )
        Text(
            if (status.host == null) {
                if (english) "Collection server is not configured; no data is sent." else "Сервер сбора не настроен: данные не отправляются."
            } else {
                if (english) "Destination: ${status.host}" else "Сервер: ${status.host}"
            },
            style = TextStyle(color = secondaryColor, fontSize = 11.sp)
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            ProxyDiagnosticsChoice(
                label = if (english) "Rate app" else "Оценить",
                modifier = Modifier.weight(1f),
                onClick = { showReviewDialog = true }
            )
            ProxyDiagnosticsChoice(
                label = if (english) "Reviews" else "Отзывы",
                modifier = Modifier.weight(1f),
                onClick = { openUrl(context, InstallTelemetry.reviewsListUrl()) }
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            ProxyDiagnosticsChoice(
                label = if (english) "Web review" else "Отзыв с фото",
                modifier = Modifier.weight(1f),
                onClick = { openUrl(context, InstallTelemetry.reviewsUrl()) }
            )
            ProxyDiagnosticsChoice(
                label = if (english) "Feedback" else "Идея / Баг",
                modifier = Modifier.weight(1f),
                onClick = { openUrl(context, InstallTelemetry.feedbackUrl()) }
            )
        }
    }

    if (showReviewDialog) {
        InAppReviewDialog(
            english = english,
            onDismiss = { showReviewDialog = false }
        )
    }
}

/** Shows unobtrusive error feedback or dismissible in-app review prompt. */
@Composable
internal fun InstallTelemetryFirstRunNotice(english: Boolean = false, modifier: Modifier = Modifier) {
    val status by InstallTelemetry.status.collectAsState()
    val colors = NeumorphismTheme.colors
    val context = LocalContext.current
    var showReviewDialog by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (status.recentErrorCode != null) {
            NeumorphicCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Feedback, contentDescription = null, tint = colors.accent)
                        Text(
                            if (english) "Something went wrong" else "Произошла ошибка",
                            style = TextStyle(color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold),
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { InstallTelemetry.dismissErrorPrompt() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                    Text(
                        if (english) "Want to briefly describe what happened?" else "Хотите коротко описать проблему?",
                        style = TextStyle(color = colors.textMuted, fontSize = 12.sp)
                    )
                    ProxyDiagnosticsChoice(
                        label = if (english) "Report bug" else "Описать проблему",
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            openUrl(context, InstallTelemetry.feedbackUrl())
                            InstallTelemetry.dismissErrorPrompt()
                        }
                    )
                }
            }
        }

        if (status.showReviewPrompt) {
            NeumorphicCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.RateReview, contentDescription = null, tint = colors.accent)
                        Text(
                            if (english) "Enjoying the app?" else "Нравится приложение?",
                            style = TextStyle(color = colors.textPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        if (english) "A quick rating helps us improve." else "Быстрая оценка 1–5 звёзд поможет сделать приложение лучше.",
                        style = TextStyle(color = colors.textMuted, fontSize = 12.sp)
                    )
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        if (maxWidth < 310.dp || LocalDensity.current.fontScale > 1.25f) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                ProxyDiagnosticsChoice(if (english) "Rate" else "Оценить", Modifier.fillMaxWidth()) {
                                    showReviewDialog = true
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ProxyDiagnosticsChoice(if (english) "Later" else "Позже", Modifier.weight(1f)) {
                                        InstallTelemetry.remindReviewLater()
                                    }
                                    ProxyDiagnosticsChoice(if (english) "Don't ask" else "Не спрашивать", Modifier.weight(1f)) {
                                        InstallTelemetry.dismissReviewForever()
                                    }
                                }
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                ProxyDiagnosticsChoice(if (english) "Rate" else "Оценить", Modifier.weight(1f)) {
                                    showReviewDialog = true
                                }
                                ProxyDiagnosticsChoice(if (english) "Later" else "Позже", Modifier.weight(1f)) {
                                    InstallTelemetry.remindReviewLater()
                                }
                                ProxyDiagnosticsChoice(if (english) "No" else "Не спрашивать", Modifier.weight(1.2f)) {
                                    InstallTelemetry.dismissReviewForever()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showReviewDialog) {
        InAppReviewDialog(
            english = english,
            onDismiss = { showReviewDialog = false }
        )
    }
}

@Composable
private fun InAppReviewDialog(
    english: Boolean,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val colors = NeumorphismTheme.colors
    var rating by remember { mutableIntStateOf(5) }
    var message by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        containerColor = colors.bgBase,
        title = {
            Text(
                if (english) "Rate app" else "Оценить приложение",
                style = TextStyle(color = colors.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    for (star in 1..5) {
                        IconButton(onClick = { rating = star }, enabled = !submitting) {
                            Icon(
                                imageVector = if (star <= rating) Icons.Default.Star else Icons.Default.StarBorder,
                                contentDescription = "$star",
                                tint = if (star <= rating) Color(0xFFF59E0B) else colors.textMuted,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = message,
                    onValueChange = { if (it.length <= 2000) message = it },
                    enabled = !submitting,
                    label = { Text(if (english) "Comment (optional)" else "Комментарий (необязательно)") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    onClick = { openUrl(context, InstallTelemetry.reviewsUrl()) },
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(if (english) "Add screenshots on web" else "Открыть форму с фото")
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !submitting,
                onClick = {
                    submitting = true
                    InstallTelemetry.submitReview(rating, message.ifBlank { null }) { ok ->
                        submitting = false
                        val toastText = if (ok) {
                            if (english) "Thanks for your rating!" else "Спасибо за оценку!"
                        } else {
                            if (english) "Could not send rating. Try later." else "Не удалось отправить оценку. Попробуйте позже."
                        }
                        Toast.makeText(context, toastText, Toast.LENGTH_SHORT).show()
                        if (ok) onDismiss()
                    }
                }
            ) {
                Text(if (submitting) "..." else if (english) "Send" else "Отправить")
            }
        },
        dismissButton = {
            TextButton(enabled = !submitting, onClick = onDismiss) {
                Text(if (english) "Cancel" else "Отмена")
            }
        }
    )
}

@Composable
private fun ProxyDiagnosticsChoice(label: String, modifier: Modifier, onClick: () -> Unit) {
    val colors = NeumorphismTheme.colors
    OutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        border = BorderStroke(1.dp, colors.borderSubtle),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.insetBg, contentColor = colors.accent)
    ) {
        Text(label, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold), maxLines = 1)
    }
}
