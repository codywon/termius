package com.termius.clone.ui.screens

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.termius.clone.data.local.AppDatabase
import com.termius.clone.data.model.HostEntity
import com.termius.clone.terminal.session.SessionManager
import com.termius.clone.terminal.session.SessionState
import com.termius.clone.ui.theme.*
import com.termius.clone.util.Strings
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostListScreen(
    onNavigateToTerminal: () -> Unit,
    onNavigateToSftpForHost: (HostEntity) -> Unit,
    onNavigateToAi: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { AppDatabase.getDatabase(context) }

    val hosts by db.hostDao().getAllHosts().collectAsState(initial = emptyList())
    val identities by db.identityDao().getAllIdentities().collectAsState(initial = emptyList())
    val sessions by SessionManager.sessions.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var selectedTag by remember { mutableStateOf("全部") }
    var hostToEdit by remember { mutableStateOf<HostEntity?>(null) }
    var showEditDialog by remember { mutableStateOf(false) }

    // 动态提取用户实际存在的标签
    val existingTags = remember(hosts) {
        val tags = hosts.map { it.groupName.trim() }.filter { it.isNotEmpty() }.distinct()
        if (tags.isEmpty()) emptyList() else listOf("全部") + tags
    }

    LaunchedEffect(existingTags) {
        if (selectedTag != "全部" && selectedTag !in existingTags) {
            selectedTag = "全部"
        }
    }

    val filteredHosts = remember(hosts, searchQuery, selectedTag) {
        hosts.filter { host ->
            val matchQuery = searchQuery.isBlank() ||
                host.label.contains(searchQuery, ignoreCase = true) ||
                host.hostname.contains(searchQuery, ignoreCase = true) ||
                host.groupName.contains(searchQuery, ignoreCase = true)

            val matchTag = if (selectedTag == "全部") true
            else host.groupName.trim().equals(selectedTag, ignoreCase = true)

            matchQuery && matchTag
        }
    }

    val theme = LocalAppTheme.current

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Surface(color = theme.surfaceContainerLow) {
                Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                    // Header Bar (对标 ConnectBot 图 1：极简沉稳)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = Strings.appTitle,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            color = theme.textPrimary
                        )

                        Spacer(modifier = Modifier.weight(1f))

                        // 当后台有活跃/已连接的会话时，提供醒目的【活跃终端 (X) ➔】快捷直达入口
                        if (sessions.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = theme.primary.copy(alpha = if (theme.isDark) 0.20f else 0.12f),
                                border = androidx.compose.foundation.BorderStroke(1.dp, theme.primary.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(onClick = onNavigateToTerminal)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .background(Color(0xFF22C55E), CircleShape)
                                    )
                                    Text(
                                        text = "活跃终端 (${sessions.size})",
                                        color = theme.primary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                        contentDescription = "Go to terminal",
                                        tint = theme.primary,
                                        modifier = Modifier.size(13.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                        }

                        // AI SRE 运维智能体入口按钮 (璀璨星辉)
                        IconButton(
                            onClick = onNavigateToAi,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = "AI 智能运维助手",
                                tint = theme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    // 搜索输入框 (紧凑极简)
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        placeholder = { Text(Strings.searchHostsPlaceholder, color = ObsidianTextMuted, fontSize = 13.sp) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = ObsidianTextMuted, modifier = Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Clear, contentDescription = "Clear", tint = ObsidianTextMuted, modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = theme.surfaceContainer,
                            unfocusedContainerColor = theme.surfaceContainer,
                            focusedBorderColor = theme.primary,
                            unfocusedBorderColor = ObsidianOutlineVariant.copy(alpha = 0.5f)
                        )
                    )

                    // 标签横向过滤栏 (仅当用户设置了标签时显示，避免堆砌虚假分类)
                    if (existingTags.size > 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            existingTags.forEach { tag ->
                                val isSelected = selectedTag == tag
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (isSelected) theme.primary.copy(alpha = 0.18f) else theme.surfaceContainer,
                                    border = if (isSelected) androidx.compose.foundation.BorderStroke(1.dp, theme.primary) else null,
                                    onClick = { selectedTag = tag }
                                ) {
                                    Text(
                                        text = tag,
                                        fontSize = 11.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelected) theme.primary else ObsidianTextSecondary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }
            }
        },
        floatingActionButton = {
            // 对标 ConnectBot 图 1 悬浮加号按钮
            FloatingActionButton(
                onClick = {
                    hostToEdit = null
                    showEditDialog = true
                },
                containerColor = theme.primary,
                contentColor = if (theme.isDark) Color.Black else Color.White,
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(Icons.Default.Add, contentDescription = Strings.addHost, modifier = Modifier.size(24.dp))
            }
        },
        containerColor = theme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (filteredHosts.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.Dns,
                            contentDescription = null,
                            tint = ObsidianTextMuted,
                            modifier = Modifier.size(48.dp)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(Strings.noHostsTitle, color = ObsidianTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(Strings.noHostsSubtitle, color = ObsidianTextSecondary, fontSize = 12.sp)
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 80.dp)
                ) {
                    items(filteredHosts, key = { it.id }) { host ->
                        val activeSession = sessions.find { it.host.id == host.id }
                        val sessionState by (activeSession?.sessionState ?: remember { kotlinx.coroutines.flow.MutableStateFlow(SessionState.DISCONNECTED) }).collectAsState()

                        ConnectBotHostItem(
                            host = host,
                            sessionState = sessionState,
                            onConnect = {
                                try {
                                    val identity = identities.find { it.id == host.identityId }
                                    SessionManager.openSession(context, host, identity)
                                    scope.launch {
                                        try {
                                            db.hostDao().updateLastConnected(host.id, System.currentTimeMillis())
                                        } catch (e: Throwable) {
                                            e.printStackTrace()
                                        }
                                    }
                                    onNavigateToTerminal()
                                } catch (e: Throwable) {
                                    e.printStackTrace()
                                    Toast.makeText(
                                        context,
                                        "连接失败: ${e.localizedMessage ?: e.message}",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            },
                            onEdit = {
                                hostToEdit = host
                                showEditDialog = true
                            },
                            onDuplicate = {
                                scope.launch {
                                    val copyHost = host.copy(
                                        id = 0L,
                                        label = "${host.label} (副本)",
                                        lastConnected = 0L
                                    )
                                    db.hostDao().insertHost(copyHost)
                                    Toast.makeText(context, if (Strings.isZh) "已复制主机" else "Host duplicated", Toast.LENGTH_SHORT).show()
                                }
                            },
                            onDelete = {
                                SessionManager.closeSessionsForHost(context, host.id)
                                scope.launch { db.hostDao().deleteHost(host) }
                            },
                            onOpenSftp = {
                                onNavigateToSftpForHost(host)
                            }
                        )
                    }
                }
            }
        }
    }

    if (showEditDialog) {
        EditHostDialog(
            hostToEdit = hostToEdit,
            identities = identities,
            onDismiss = { showEditDialog = false },
            onSave = { savedHost ->
                scope.launch {
                    val persistedHost = if (savedHost.id == 0L) {
                        val newId = db.hostDao().insertHost(savedHost)
                        savedHost.copy(id = newId)
                    } else {
                        db.hostDao().updateHost(savedHost)
                        savedHost
                    }
                    SessionManager.updateHostSessions(
                        persistedHost,
                        identities.find { it.id == persistedHost.identityId }
                    )
                    showEditDialog = false
                }
            }
        )
    }
}

/**
 * 完全对标 ConnectBot 图 1 的原生扁平主机列表项：
 * - 左侧：圆形设备图标
 * - 中间：主机别名加粗 + ssh://user@host:port 连接地址
 * - 右侧：三点操作菜单
 * - 底部分割线
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConnectBotHostItem(
    host: HostEntity,
    sessionState: SessionState?,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
    onOpenSftp: () -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }
    val theme = LocalAppTheme.current
    val colorTag = try {
        Color(android.graphics.Color.parseColor(host.colorTag))
    } catch (e: Exception) {
        theme.primary
    }

    // 联网状态判定
    val isOnline = sessionState == SessionState.CONNECTED
    val isPending = sessionState == SessionState.CONNECTING || sessionState == SessionState.AUTHENTICATING
    val isError = sessionState == SessionState.ERROR

    // 状态外圈颜色：绿圈(已联网)、黄圈(连接中)、红圈(断开或报错)、默认设备色
    val ringBorderColor = when {
        isOnline -> Color(0xFF22C55E)
        isPending -> Color(0xFFF59E0B)
        isError -> Color(0xFFEF4444)
        else -> colorTag.copy(alpha = 0.35f)
    }

    val ringBorderWidth = if (isOnline || isPending || isError) 2.dp else 1.dp

    val iconBgColor = when {
        isOnline -> Color(0xFF22C55E).copy(alpha = 0.12f)
        isPending -> Color(0xFFF59E0B).copy(alpha = 0.12f)
        isError -> Color(0xFFEF4444).copy(alpha = 0.12f)
        else -> colorTag.copy(alpha = 0.12f)
    }

    val iconTintColor = when {
        isOnline -> Color(0xFF22C55E)
        isPending -> Color(0xFFF59E0B)
        isError -> Color(0xFFEF4444)
        else -> colorTag
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Surface(
            color = Color.Transparent,
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onConnect,
                    onLongClick = { showMenu = true }
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 左侧圆形图标：根据联网与断开状态反馈红圈、绿圈、黄圈与状态角标
                Box(
                    modifier = Modifier.size(42.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(iconBgColor, CircleShape)
                            .border(ringBorderWidth, ringBorderColor, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Laptop,
                            contentDescription = null,
                            tint = iconTintColor,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    // 右下角状态指示小圆点 (在线绿点 / 异常红点 / 连接黄点)
                    if (isOnline || isPending || isError) {
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .align(Alignment.BottomEnd)
                                .background(ringBorderColor, CircleShape)
                                .border(1.5.dp, theme.background, CircleShape)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = host.label.ifBlank { host.hostname },
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            color = theme.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (host.groupName.isNotBlank() && host.groupName != "全部") {
                            Spacer(modifier = Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = theme.surfaceContainerHigh
                            ) {
                                Text(
                                    text = host.groupName,
                                    fontSize = 10.sp,
                                    color = theme.textSecondary,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(2.dp))

                    Text(
                        text = "ssh://${host.username}@${host.hostname}:${host.port}",
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        color = theme.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // 右侧：三点操作菜单
                Box {
                    val context = LocalContext.current
                    var hasKnownFingerprint by remember(showMenu, host.hostname, host.port) {
                        mutableStateOf(com.termius.clone.data.security.KnownHostsStore.hasFingerprint(host.hostname, host.port))
                    }
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = "Options",
                            tint = theme.textMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                        modifier = Modifier.background(theme.surfaceContainerHigh)
                    ) {
                        DropdownMenuItem(
                            text = { Text(Strings.connect, color = theme.textPrimary) },
                            leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null, tint = theme.primary) },
                            onClick = {
                                showMenu = false
                                onConnect()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("SFTP", color = theme.textPrimary) },
                            leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null, tint = theme.primary) },
                            onClick = {
                                showMenu = false
                                onOpenSftp()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(Strings.edit, color = theme.textPrimary) },
                            leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, tint = theme.textSecondary) },
                            onClick = {
                                showMenu = false
                                onEdit()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(Strings.copy, color = theme.textPrimary) },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null, tint = theme.textSecondary) },
                            onClick = {
                                showMenu = false
                                onDuplicate()
                            }
                        )
                        if (hasKnownFingerprint) {
                            DropdownMenuItem(
                                text = { Text(if (Strings.isZh) "重置主机指纹" else "Reset Host Key", color = theme.textPrimary) },
                                leadingIcon = { Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = theme.textSecondary) },
                                onClick = {
                                    showMenu = false
                                    com.termius.clone.data.security.KnownHostsStore.removeFingerprint(host.hostname, host.port)
                                    hasKnownFingerprint = false
                                    Toast.makeText(
                                        context,
                                        if (Strings.isZh) "已清除 ${host.hostname}:${host.port} 的主机指纹" else "Host key reset for ${host.hostname}:${host.port}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(Strings.delete, color = Color(0xFFEF4444)) },
                            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = Color(0xFFEF4444)) },
                            onClick = {
                                showMenu = false
                                onDelete()
                            }
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            color = theme.outline.copy(alpha = 0.2f),
            thickness = 0.5.dp
        )
    }
}
