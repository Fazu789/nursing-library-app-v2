package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.NursingViewModel
import com.example.ui.ScreenDestination
import com.example.ui.SearchFilterType
import com.example.ui.theme.TealPrimary
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GlobalSearchScreen(
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  onNavigateToDestination: (ScreenDestination) -> Unit,
  modifier: Modifier = Modifier
) {
  val searchQuery by viewModel.searchQuery.collectAsState()
  val activeFilter by viewModel.searchFilter.collectAsState()
  val results by viewModel.searchResults.collectAsState()
  val searchUiState by viewModel.globalSearchUiState.collectAsState()

  val filterChipsListState = rememberLazyListState(
    initialFirstVisibleItemIndex = searchUiState.filterChipsScroll.firstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = searchUiState.filterChipsScroll.firstVisibleItemScrollOffset
  )
  LaunchedEffect(filterChipsListState) {
    snapshotFlow {
      filterChipsListState.firstVisibleItemIndex to filterChipsListState.firstVisibleItemScrollOffset
    }
      .distinctUntilChanged()
      .collect { (index, offset) ->
        viewModel.saveGlobalSearchFilterChipsScroll(index, offset)
      }
  }
  DisposableEffect(filterChipsListState) {
    onDispose {
      viewModel.saveGlobalSearchFilterChipsScroll(
        filterChipsListState.firstVisibleItemIndex,
        filterChipsListState.firstVisibleItemScrollOffset
      )
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Text(
            "Search Nursing Library",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        },
        navigationIcon = {
          IconButton(
            onClick = onBackClick,
            modifier = Modifier.testTag("search_screen_back_button")
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
          }
        }
      )
    }
  ) { innerPadding ->
    Column(
      modifier = modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.background)
        .padding(innerPadding)
    ) {
      // Search Bar
      Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp
      ) {
        Column(modifier = Modifier.padding(16.dp)) {
          OutlinedTextField(
            value = searchQuery,
            onValueChange = { viewModel.setSearchQuery(it) },
            placeholder = { Text("Search by book, drug, procedure, topic...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TealPrimary) },
            trailingIcon = {
              if (searchQuery.isNotEmpty()) {
                IconButton(onClick = { viewModel.setSearchQuery("") }) {
                  Icon(Icons.Default.Clear, contentDescription = "Clear search")
                }
              }
            },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("global_search_input"),
            shape = RoundedCornerShape(12.dp),
            singleLine = true
          )

          Spacer(modifier = Modifier.height(10.dp))

          // Filter Chips
          LazyRow(
            state = filterChipsListState,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("global_search_filter_chips_row")
          ) {
            items(SearchFilterType.values()) { filter ->
              FilterChip(
                selected = activeFilter == filter,
                onClick = { viewModel.setSearchFilter(filter) },
                label = { Text(filter.label) },
                modifier = Modifier
                  .defaultMinSize(minHeight = 48.dp)
                  .testTag("search_filter_${filter.name}")
              )
            }
          }
        }
      }

      if (searchQuery.isBlank()) {
        // Search Suggestions & Empty State
        Column(
          modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.Center
        ) {
          Icon(
            imageVector = Icons.Default.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(54.dp)
          )
          Spacer(modifier = Modifier.height(12.dp))
          Text(
            text = "Search Educational Content",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
          )
          Spacer(modifier = Modifier.height(6.dp))
          Text(
            text = "Find textbooks, systematic reviews, syllabus documents, clinical procedures, and care plans in one place.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
          )

          Spacer(modifier = Modifier.height(20.dp))

          Text(
            text = "Popular Searches:",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
          )
          Spacer(modifier = Modifier.height(8.dp))

          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            SuggestionChip(
              onClick = { viewModel.setSearchQuery("Potter & Perry") },
              label = { Text("Potter & Perry") }
            )
            SuggestionChip(
              onClick = { viewModel.setSearchQuery("Foley") },
              label = { Text("Foley Catheter") }
            )
            SuggestionChip(
              onClick = { viewModel.setSearchQuery("Sepsis") },
              label = { Text("Sepsis Bundle") }
            )
            SuggestionChip(
              onClick = { viewModel.setSearchQuery("Pharmacology") },
              label = { Text("Pharmacology") }
            )
            SuggestionChip(
              onClick = { viewModel.setSearchQuery("Care Plan") },
              label = { Text("Care Plans") }
            )
          }
        }
      } else if (results.isEmpty()) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
          contentAlignment = Alignment.Center
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
              text = "No results found for \"$searchQuery\"",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
              text = "Try a different keyword or select '${SearchFilterType.ALL.label}'.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center
            )
          }
        }
      } else {
        // Results List
        key(searchQuery, activeFilter) {
          val resultsListState = rememberLazyListState(
            initialFirstVisibleItemIndex = searchUiState.resultsListScroll.firstVisibleItemIndex,
            initialFirstVisibleItemScrollOffset = searchUiState.resultsListScroll.firstVisibleItemScrollOffset
          )
          LaunchedEffect(resultsListState) {
            snapshotFlow {
              resultsListState.firstVisibleItemIndex to resultsListState.firstVisibleItemScrollOffset
            }
              .distinctUntilChanged()
              .collect { (index, offset) ->
                viewModel.saveGlobalSearchResultsScroll(index, offset)
              }
          }
          DisposableEffect(resultsListState) {
            onDispose {
              viewModel.saveGlobalSearchResultsScroll(
                resultsListState.firstVisibleItemIndex,
                resultsListState.firstVisibleItemScrollOffset
              )
            }
          }

          LazyColumn(
            state = resultsListState,
            modifier = Modifier
              .fillMaxSize()
              .testTag("global_search_results_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            item {
              Text(
                text = "${results.size} Search Results Found",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }

            items(results, key = { "${it.typeLabel}_${it.id}" }) { item ->
            Card(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { onNavigateToDestination(item.destination) }
                .testTag("search_result_${item.id}"),
              shape = RoundedCornerShape(10.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              border = CardDefaults.outlinedCardBorder()
            ) {
              Column(modifier = Modifier.padding(14.dp)) {
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(4.dp)
                  ) {
                    Text(
                      text = item.typeLabel,
                      color = MaterialTheme.colorScheme.onPrimaryContainer,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                  }
                  Text(
                    text = item.category,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                  )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                  text = item.title,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(2.dp))

                Text(
                  text = item.subtitle,
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }
          }
        }
        }
      }
    }
  }
}
