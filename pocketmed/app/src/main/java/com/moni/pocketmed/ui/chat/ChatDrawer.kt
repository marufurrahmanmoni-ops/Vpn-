package com.moni.pocketmed.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Attachment
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.moni.pocketmed.R
import com.moni.pocketmed.data.ConversationSummary
import com.moni.pocketmed.ui.Routes

@Composable
fun ChatDrawer(vm: ChatViewModel, onSelect: () -> Unit, navigate: (String) -> Unit) {
    val list by vm.conversations.collectAsState()
    val query by vm.search.collectAsState()
    val current by vm.conversationId.collectAsState()
    ModalDrawerSheet(Modifier.width(310.dp)) {
        Column(Modifier.padding(12.dp)) {
            ExtendedFloatingActionButton(
                onClick = { vm.newChat(); onSelect() },
                icon = { Icon(Icons.Default.Add, null) },
                text = { Text(stringResource(R.string.new_chat)) },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = query, onValueChange = { vm.search.value = it },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                placeholder = { Text(stringResource(R.string.search_chats)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            )
        }
        LazyColumn(Modifier.weight(1f)) {
            if (list.isEmpty()) item {
                Text(stringResource(R.string.no_chats), Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(list, key = { it.id }) { c ->
                ConversationRow(c, selected = c.id == current, vm = vm, onOpen = { vm.open(c.id); onSelect() })
            }
        }
        HorizontalDivider()
        NavItem(Icons.Outlined.Memory, R.string.models) { navigate(Routes.MODELS) }
        NavItem(Icons.Outlined.Attachment, R.string.attachment_manager) { navigate(Routes.ATTACHMENTS) }
        NavItem(Icons.Outlined.Speed, R.string.performance) { navigate(Routes.PERFORMANCE) }
        NavItem(Icons.Outlined.PhoneAndroid, R.string.device_check) { navigate(Routes.DEVICE) }
        NavItem(Icons.Outlined.Settings, R.string.settings) { navigate(Routes.SETTINGS) }
        NavItem(Icons.Outlined.PrivacyTip, R.string.privacy_security) { navigate(Routes.PRIVACY) }
        NavItem(Icons.Outlined.Info, R.string.about) { navigate(Routes.ABOUT) }
    }
}

@Composable
private fun NavItem(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, onClick: () -> Unit) {
    NavigationDrawerItem(
        icon = { Icon(icon, null) }, label = { Text(stringResource(label)) },
        selected = false, onClick = onClick, modifier = Modifier.padding(horizontal = 8.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationRow(c: ConversationSummary, selected: Boolean, vm: ChatViewModel, onOpen: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Box {
        NavigationDrawerItem(
            label = { Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            icon = if (c.pinned) ({ Icon(Icons.Default.PushPin, null, Modifier.size(16.dp)) }) else null,
            badge = {
                IconButton(onClick = { menu = true }, Modifier.size(28.dp)) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.more), Modifier.size(18.dp))
                }
            },
            selected = selected,
            onClick = onOpen,
            modifier = Modifier.padding(horizontal = 8.dp).combinedClickable(onClick = onOpen, onLongClick = { menu = true }),
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.rename)) }, leadingIcon = { Icon(Icons.Default.Edit, null) },
                onClick = { menu = false; renaming = true })
            DropdownMenuItem(text = { Text(stringResource(if (c.pinned) R.string.unpin else R.string.pin)) },
                leadingIcon = { Icon(Icons.Default.PushPin, null) }, onClick = { menu = false; vm.togglePin(c) })
            DropdownMenuItem(text = { Text(stringResource(R.string.delete)) }, leadingIcon = { Icon(Icons.Default.Delete, null) },
                onClick = { menu = false; deleting = true })
        }
    }
    if (renaming) {
        var name by remember { mutableStateOf(c.title) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.rename)) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { renaming = false; vm.rename(c.id, name) }) { Text(stringResource(R.string.save)) } },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.delete_chat_q)) },
            text = { Text(stringResource(R.string.delete_chat_body)) },
            confirmButton = { TextButton(onClick = { deleting = false; vm.delete(c.id) }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
