package ua.com.programmer.pick.presentation.documents

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import ua.com.programmer.pick.R
import ua.com.programmer.pick.domain.model.DocumentState
import ua.com.programmer.pick.presentation.common.EmptyState
import ua.com.programmer.pick.presentation.common.PickAppBar
import ua.com.programmer.pick.presentation.common.SearchBar
import ua.com.programmer.pick.presentation.common.SessionBanner
import ua.com.programmer.pick.presentation.common.NoticesHost
import ua.com.programmer.pick.presentation.common.OfflineBanner

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentsScreen(
    modifier: Modifier = Modifier,
    viewModel: DocumentsViewModel = hiltViewModel(),
    onNavigateBack: (() -> Unit)? = null,
    onNavigate: (String) -> Unit,
    onSelectDocumentType: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())

    LaunchedEffect(Unit) {
        viewModel.selectDocumentType.collect { onSelectDocumentType() }
    }

    LifecycleResumeEffect(Unit) {
        viewModel.onRefresh()
        onPauseOrDispose { }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(DocumentsViewModel.LIST_POLL_INTERVAL_MS)
                viewModel.pollDocuments()
            }
        }
    }
    var searchQuery by remember { mutableStateOf("") }
    var showOverflow by remember { mutableStateOf(false) }

    val filteredDocuments = remember(uiState.documents, searchQuery) {
        if (searchQuery.isBlank()) {
            uiState.documents
        } else {
            uiState.documents.filter { doc ->
                doc.number.contains(searchQuery, ignoreCase = true) ||
                        doc.clientName?.contains(searchQuery, ignoreCase = true) == true
            }
        }
            // Parked documents wait below the work at hand.
            .sortedBy { it.state == DocumentState.PARKED }
    }

    Scaffold(
        modifier = modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        snackbarHost = { NoticesHost() },
        topBar = {
            PickAppBar(
                title = uiState.selectedTypeTitle ?: stringResource(R.string.documents),
                onNavigateBack = onNavigateBack,
                scrollBehavior = scrollBehavior,
                actions = {
                    if (uiState.canJoinReceiving) {
                        IconButton(onClick = { showOverflow = true }) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = stringResource(R.string.more_actions_cd)
                            )
                        }
                        DropdownMenu(
                            expanded = showOverflow,
                            onDismissRequest = { showOverflow = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.task_join_receiving)) },
                                onClick = {
                                    showOverflow = false
                                    viewModel.onJoinReceiving(onNavigate)
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            OfflineBanner(isOffline = !uiState.isOnline)
            SessionBanner(sessionLost = uiState.sessionLost)

            // Search bar
            SearchBar(
                query = searchQuery,
                onQueryChange = { searchQuery = it },
                modifier = Modifier.fillMaxWidth()
            )

            // Content
            PullToRefreshBox(
                isRefreshing = uiState.isRefreshing,
                onRefresh = viewModel::onRefresh,
                modifier = Modifier.fillMaxSize()
            ) {
                when {
                    uiState.isLoading -> {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .size(48.dp)
                                .align(Alignment.Center)
                        )
                    }

                    uiState.errorMessage != null -> {
                        val errKey = uiState.errorMessage
                        val errText = if (errKey == DocumentsViewModel.ERROR_LOADING_DOCUMENTS) {
                            stringResource(R.string.error_loading_documents)
                        } else {
                            errKey ?: ""
                        }
                        Text(
                            text = errText,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(16.dp)
                        )
                    }

                    filteredDocuments.isEmpty() -> {
                        EmptyState(
                            message = stringResource(R.string.no_documents_description),
                            title = stringResource(R.string.no_documents),
                            icon = R.drawable.outline_description_24
                        )
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(vertical = 8.dp)
                        ) {
                            items(
                                items = filteredDocuments,
                                key = { it.id }
                            ) { doc ->
                                DocumentListItem(
                                    document = doc,
                                    onClick = { id -> viewModel.onDocumentClick(id, onNavigate) },
                                    requiresPlan = uiState.documentTypeConfigs[doc.type]
                                        ?.requiresPlanOrDefault() ?: true
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
