package com.inkreader.ui.shelf

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inkreader.R
import com.inkreader.data.net.WifiUploadServer
import com.inkreader.data.net.WifiInbox
import com.inkreader.ui.reader.InkSheet
import com.inkreader.ui.theme.LocalInkPalette
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * WiFi 传书抽屉。
 *
 * 形态和「添加书籍」一致：从底部升起的抽屉、高度按内容自适应（[InkSheet] 的
 * wrapContentHeight 模式），不占满整屏。
 *
 * 抽屉里给出：地址卡（含服务状态与开关）、已收到文件列表、底部导入按钮。
 * 服务**不自动启动**，点「开启服务」才监听端口，关掉抽屉自动停止。
 * 颜色全部取 [LocalInkPalette]，五套主题自动适配。
 */
@Composable
internal fun WifiTransferSheet(
    onDismiss: () -> Unit,
    onImport: (List<File>) -> Unit
) {
    val p = LocalInkPalette.current
    val ctx = LocalContext.current
    val addresses = remember { lanAddresses(ctx) }
    // 收件目录就是"待导入"的真实来源：关掉抽屉再进来，列表还在
    val inboxDir = remember { File(ctx.cacheDir, WifiUploadServer.INBOX_DIR) }
    val received = remember {
        mutableStateListOf<File>().apply {
            // 兜底清一次 48 小时前的旧文件，再把现有文件列出来
            WifiInbox.sweep(inboxDir)
            addAll(inboxDir.listFiles()?.sortedBy { it.lastModified() } ?: emptyList())
        }
    }
    var running by remember { mutableStateOf(false) }
    var token by remember { mutableStateOf<String?>(null) }
    var server by remember { mutableStateOf<WifiUploadServer?>(null) }
    val main = remember { Handler(Looper.getMainLooper()) }

    fun stopServer() {
        runCatching { server?.stop() }
        server = null
        running = false
    }

    DisposableEffect(Unit) {
        onDispose { runCatching { server?.stop() } }
    }

    InkSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.wifi_sheet_title),
        wrapContentHeight = true
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text(
                stringResource(R.string.wifi_page_intro),
                color = p.textSecondary, fontSize = 13.sp, lineHeight = 18.sp
            )
            Spacer(Modifier.height(12.dp))

            // 地址卡
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(p.surfaceHigh)
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                if (addresses.isEmpty()) {
                    Text(
                        stringResource(R.string.wifi_no_network),
                        color = p.accent, fontSize = 14.sp
                    )
                } else {
                    val url = token?.let { t -> WifiUploadServer.urlFor(addresses.first(), t) }
                        ?: WifiUploadServer.urlFor(addresses.first(), "……")
                    Text(
                        url,
                        color = p.textPrimary, fontSize = 17.sp,
                        fontFamily = FontFamily.Monospace, lineHeight = 23.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(if (running) R.string.wifi_service_on else R.string.wifi_service_off),
                            color = if (running) p.accent else p.textSecondary, fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        if (token != null) {
                            Text(
                                stringResource(R.string.wifi_copy),
                                color = p.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        copyToClipboard(ctx, url)
                                        Toast.makeText(ctx, ctx.getString(R.string.wifi_copied), Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            // 开启 / 停止服务
            Box(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (addresses.isEmpty()) p.surfaceHigh else p.accent)
                    .clickable(enabled = addresses.isNotEmpty()) {
                        if (running) {
                            stopServer()
                        } else {
                            val fresh = WifiUploadServer.newToken()
                            val created = WifiUploadServer(
                                inbox = File(ctx.cacheDir, WifiUploadServer.INBOX_DIR),
                                token = fresh,
                                onFiles = { files -> main.post { received += files } }
                            )
                            val started = runCatching {
                                created.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                                true
                            }.getOrDefault(false)
                            if (started) {
                                server = created
                                token = fresh
                                running = true
                            } else {
                                Toast.makeText(ctx, ctx.getString(R.string.wifi_no_network), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    stringResource(if (running) R.string.wifi_stop else R.string.wifi_start),
                    color = when {
                        addresses.isEmpty() -> p.textFaint
                        p.isDark -> p.background
                        else -> androidx.compose.ui.graphics.Color.White
                    },
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.wifi_files_title),
                    color = p.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (received.isNotEmpty()) {
                    Text("${received.size}", color = p.textSecondary, fontSize = 12.sp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.wifi_files_clear_all),
                        color = p.accent, fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                WifiInbox.discard(received.toList())
                                received.clear()
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            if (received.isEmpty()) {
                Text(
                    stringResource(R.string.wifi_files_empty),
                    color = p.textFaint, fontSize = 12.sp,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            } else {
                // 文件多时只让列表自己滚，抽屉高度不跟着膨胀
                Column(Modifier.fillMaxWidth().heightIn(max = 132.dp).verticalScroll(rememberScrollState())) {
                    received.forEach { file ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                file.name, color = p.textPrimary, fontSize = 13.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(formatSize(file.length()), color = p.textSecondary, fontSize = 11.sp)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "×",
                                color = p.textFaint, fontSize = 18.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        WifiInbox.discard(listOf(file))
                                        received.remove(file)
                                    }
                                    .padding(horizontal = 6.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            // 底部导入
            Box(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (received.isEmpty()) p.surfaceHigh else p.accentSoft)
                    .clickable(enabled = received.isNotEmpty()) {
                        val files = received.toList()
                        stopServer()
                        onImport(files)
                    }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    stringResource(R.string.wifi_import_now, received.size),
                    color = if (received.isEmpty()) p.textFaint else p.accent,
                    fontSize = 15.sp, fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.wifi_footer) + "\n" + stringResource(R.string.wifi_security),
                color = p.textFaint, fontSize = 11.sp, lineHeight = 16.sp
            )
            Spacer(Modifier.height(14.dp))
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    runCatching { manager.setPrimaryClip(ClipData.newPlainText("url", text)) }
}

private fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format("%.1f MB", bytes / 1048576.0)
    else -> String.format("%.2f GB", bytes / 1073741824.0)
}

/**
 * 本机局域网地址：优先取当前活动网络的站点本地地址（WiFi 下即 192.168.x.x），
 * 拿不到再扫网卡，并排除 VPN / 点对点接口（否则会冒出 172.19.0.1 这种 tun 地址）。
 */
private fun lanAddresses(context: Context): List<String> {
    val fromActive = runCatching {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = cm?.activeNetwork ?: return@runCatching emptyList()
        cm.getLinkProperties(network)?.linkAddresses
            ?.mapNotNull { it.address as? Inet4Address }
            ?.filter { it.isSiteLocalAddress }
            ?.mapNotNull { it.hostAddress }
            ?: emptyList()
    }.getOrDefault(emptyList())
    if (fromActive.isNotEmpty()) return fromActive.distinct()
    return runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .filterNot { nic ->
                val n = nic.name.lowercase()
                n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("utun") ||
                    n.startsWith("ipsec") || n.startsWith("rmnet") || n.startsWith("clat")
            }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress && !it.isLoopbackAddress }
            .mapNotNull { it.hostAddress }
            .distinct()
    }.getOrDefault(emptyList())
}
