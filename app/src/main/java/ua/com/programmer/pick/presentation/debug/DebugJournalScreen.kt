package ua.com.programmer.pick.presentation.debug

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import ua.com.programmer.pick.data.debug.DebugJournal
import ua.com.programmer.pick.data.local.database.entity.DebugJournalEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import ua.com.programmer.pick.R
import ua.com.programmer.pick.presentation.common.PickAppBar
import ua.com.programmer.pick.presentation.common.EmptyState
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.isSystemInDarkTheme
import ua.com.programmer.pick.ui.theme.FiraMono
import ua.com.programmer.pick.ui.theme.WarningTextDark
import ua.com.programmer.pick.ui.theme.WarningTextLight

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugJournalScreen(
    onNavigateBack: () -> Unit,
    viewModel: DebugJournalViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsState()
    var menuExpanded by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            PickAppBar(
                title = stringResource(R.string.debug_journal),
                onNavigateBack = onNavigateBack,
                actions = {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.more_actions_cd))
                    }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.debug_journal_flush)) }, onClick = {
                            menuExpanded = false; viewModel.flushNow()
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.debug_journal_prune)) }, onClick = {
                            menuExpanded = false; viewModel.pruneNow()
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.debug_journal_clear)) }, onClick = {
                            menuExpanded = false; viewModel.clearAll()
                        })
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                state.isLoading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                !state.isAdmin -> EmptyState(message = stringResource(R.string.debug_journal_admin_only))
                state.events.isEmpty() -> EmptyState(message = stringResource(R.string.debug_journal_empty))
                else -> EventList(state.groupByDocument)
            }
        }
    }
}

@Composable
private fun EventList(grouped: Map<String?, List<DebugJournalEntity>>) {
    LazyColumn(Modifier.fillMaxSize()) {
        grouped.forEach { (docId, events) ->
            item(key = "header-${docId ?: "none"}") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    // Guided-task rows key on "task:<id>" when the task is not
                    // bound to a document, so they group like any document.
                    Text(
                        text = when {
                            docId == null -> stringResource(R.string.debug_journal_session)
                            docId.startsWith("task:") -> stringResource(R.string.debug_journal_task_fmt, docId.removePrefix("task:"))
                            else -> stringResource(R.string.debug_journal_document_fmt, docId)
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = stringResource(R.string.debug_journal_events_fmt, events.size),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                HorizontalDivider()
            }
            items(events, key = { it.id }) { evt ->
                EventRow(evt)
                HorizontalDivider()
            }
        }
    }
}

private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

@Composable
private fun EventRow(e: DebugJournalEntity) {
    val color = when (e.severity) {
        DebugJournal.SEVERITY_ERROR -> MaterialTheme.colorScheme.error
        DebugJournal.SEVERITY_WARN -> if (isSystemInDarkTheme()) WarningTextDark else WarningTextLight
        else -> MaterialTheme.colorScheme.onSurface
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = timeFmt.format(Date(e.createdAt)),
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FiraMono
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = e.eventType,
                style = MaterialTheme.typography.labelMedium,
                color = color
            )
            e.stage?.let {
                Spacer(Modifier.width(8.dp))
                Text(text = "[$it]", style = MaterialTheme.typography.labelSmall)
            }
        }
        Text(text = e.message, style = MaterialTheme.typography.bodySmall)
        e.payloadJson?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FiraMono,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
