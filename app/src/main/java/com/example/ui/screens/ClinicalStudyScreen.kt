package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.*
import com.example.ui.NursingViewModel
import com.example.ui.components.DosageCalculatorDialog
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ClinicalStudyScreen(
  viewModel: NursingViewModel,
  onOpenProcedure: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  val procedures by viewModel.procedures.collectAsState()
  val carePlans by viewModel.carePlans.collectAsState()
  val drugs by viewModel.drugs.collectAsState()

  var clinicalSubTab by remember { mutableStateOf(0) } // 0: Procedures, 1: Care Plans, 2: Drug Info
  var selectedCarePlan by remember { mutableStateOf<NursingCarePlan?>(null) }
  var selectedDrug by remember { mutableStateOf<DrugInfo?>(null) }
  var showDosageModal by remember { mutableStateOf(false) }

  if (showDosageModal) {
    DosageCalculatorDialog(onDismiss = { showDosageModal = false })
  }

  // Care Plan Detail Dialog
  selectedCarePlan?.let { plan ->
    CarePlanDetailDialog(carePlan = plan, onDismiss = { selectedCarePlan = null })
  }

  // Drug Detail Dialog
  selectedDrug?.let { drug ->
    DrugDetailDialog(drug = drug, onDismiss = { selectedDrug = null })
  }

  Column(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background)
  ) {
    // CLINICAL NURSING RESOURCES SECTION
    // Educational Disclaimer Warning
    Surface(
        color = AmberAlert.copy(alpha = 0.1f),
        modifier = Modifier.fillMaxWidth()
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          Icon(Icons.Default.Info, contentDescription = null, tint = AmberAlert, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = "Educational Reference Only. Always verify against current hospital/institutional protocols.",
            style = MaterialTheme.typography.labelSmall,
            color = AmberAlert
          )
        }
      }

      // Clinical Sub-tabs & Dosage Calc button
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        ScrollableTabRow(
          selectedTabIndex = clinicalSubTab,
          edgePadding = 0.dp,
          modifier = Modifier.weight(1f),
          containerColor = Color.Transparent
        ) {
          Tab(
            selected = clinicalSubTab == 0,
            onClick = { clinicalSubTab = 0 },
            text = { Text("Procedures (${procedures.size})") }
          )
          Tab(
            selected = clinicalSubTab == 1,
            onClick = { clinicalSubTab = 1 },
            text = { Text("Care Plans (${carePlans.size})") }
          )
          Tab(
            selected = clinicalSubTab == 2,
            onClick = { clinicalSubTab = 2 },
            text = { Text("Drug Directory (${drugs.size})") }
          )
        }

        IconButton(
          onClick = { showDosageModal = true },
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag("open_dosage_calculator_button")
        ) {
          Icon(
            imageVector = Icons.Default.Calculate,
            contentDescription = "Dosage Calculator",
            tint = MaterialTheme.colorScheme.primary
          )
        }
      }

      LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        if (clinicalSubTab == 0) {
          // Procedures list
          if (procedures.isEmpty()) {
            item {
              ClinicalEmptyStateCard(
                icon = Icons.Default.Healing,
                title = "No clinical procedures published yet",
                subtitle = "Verified clinical skill protocols will appear here once published.",
                tag = "clinical_empty_procedures"
              )
            }
          } else {
          items(procedures) { proc ->
            Card(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { onOpenProcedure(proc.id) }
                .testTag("procedure_item_${proc.id}"),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
              border = CardDefaults.outlinedCardBorder()
            ) {
              Column(modifier = Modifier.padding(14.dp)) {
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                  Surface(
                    color = SageAccent.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(4.dp)
                  ) {
                    Text(
                      text = proc.category,
                      color = SageAccent,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                  }
                  Text(
                    text = "${proc.steps.size} Clinical Steps",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                  )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                  text = proc.title,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                  text = proc.overview,
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(8.dp))

                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                  Text(
                    text = "Equipment: ${proc.requiredEquipment.size} items required",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp)
                  )
                  Text(
                    text = "View Protocol →",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                  )
                }
              }
            }
          }
          }
        } else if (clinicalSubTab == 1) {
          // Care plans list
          if (carePlans.isEmpty()) {
            item {
              ClinicalEmptyStateCard(
                icon = Icons.Default.Assignment,
                title = "No nursing care plans published yet",
                subtitle = "Published NANDA-I aligned care plans will appear here when available.",
                tag = "clinical_empty_care_plans"
              )
            }
          } else {
          items(carePlans) { plan ->
            Card(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { selectedCarePlan = plan },
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
              border = CardDefaults.outlinedCardBorder()
            ) {
              Column(modifier = Modifier.padding(14.dp)) {
                Surface(
                  color = MaterialTheme.colorScheme.primaryContainer,
                  shape = RoundedCornerShape(4.dp)
                ) {
                  Text(
                    text = "NANDA-I Aligned Care Plan",
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                  )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                  text = plan.conditionName,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                  text = "Diagnosis: ${plan.nandaDiagnosis}",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.primary,
                  fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                  text = "Related to: ${plan.relatedTo}",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                  Text(
                    text = "${plan.interventions.size} Evidence-Based Interventions",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 8.dp)
                  )
                  Text(
                    text = "Open Full Plan →",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                  )
                }
              }
            }
          }
          }
        } else {
          // Drug Directory list
          if (drugs.isEmpty()) {
            item {
              ClinicalEmptyStateCard(
                icon = Icons.Default.Medication,
                title = "No drug monographs published yet",
                subtitle = "Verified drug formulary references will appear here. You can still use the Dosage Calculator above.",
                tag = "clinical_empty_drugs"
              )
            }
          } else {
          items(drugs) { drug ->
            Card(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { selectedDrug = drug },
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
              border = CardDefaults.outlinedCardBorder()
            ) {
              Column(modifier = Modifier.padding(14.dp)) {
                FlowRow(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.spacedBy(8.dp),
                  verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                  Text(
                    text = drug.genericName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                  )
                  Surface(
                    color = SageAccent.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(4.dp)
                  ) {
                    Text(
                      text = drug.classification,
                      color = SageAccent,
                      style = MaterialTheme.typography.labelSmall,
                      fontWeight = FontWeight.Bold,
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                  }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                  text = "Brand Names: ${drug.brandNames.joinToString(", ")}",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                  text = "Adult Dose: ${drug.typicalAdultDosage}",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurface
                )
                if (drug.blackBoxWarning != null) {
                  Spacer(modifier = Modifier.height(4.dp))
                  Surface(
                    color = RoseAlert.copy(alpha = 0.1f),
                    shape = RoundedCornerShape(4.dp)
                  ) {
                    Row(
                      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                      verticalAlignment = Alignment.CenterVertically
                    ) {
                      Icon(Icons.Default.Warning, contentDescription = null, tint = RoseAlert, modifier = Modifier.size(12.dp))
                      Spacer(modifier = Modifier.width(4.dp))
                      Text(
                        text = "FDA Black Box Warning",
                        color = RoseAlert,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold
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
  }
}

@Composable
private fun ClinicalEmptyStateCard(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  title: String,
  subtitle: String,
  tag: String
) {
  Card(
    modifier = Modifier
      .fillMaxWidth()
      .padding(top = 12.dp)
      .testTag(tag),
    shape = RoundedCornerShape(14.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = CardDefaults.outlinedCardBorder()
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        modifier = Modifier.size(40.dp),
        tint = MaterialTheme.colorScheme.outline
      )
      Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center
      )
    }
  }
}

@Composable
fun CarePlanDetailDialog(carePlan: NursingCarePlan, onDismiss: () -> Unit) {
  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Card(
      modifier = Modifier
        .fillMaxWidth(0.94f)
        .widthIn(max = 560.dp)
        .heightIn(max = 680.dp),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
      LazyColumn(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        item {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = carePlan.conditionName,
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp)
            )
            IconButton(
              onClick = onDismiss,
              modifier = Modifier.minimumInteractiveComponentSize()
            ) {
              Icon(Icons.Default.Close, contentDescription = "Close")
            }
          }
        }
        item {
          Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(modifier = Modifier.padding(10.dp)) {
              Text(
                "NANDA-I Nursing Diagnosis:",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
              )
              Text(
                carePlan.nandaDiagnosis,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer
              )
            }
          }
        }
        item {
          Text(text = "Related To: ${carePlan.relatedTo}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
          Spacer(modifier = Modifier.height(4.dp))
          Text(text = "As Evidenced By: ${carePlan.asEvidencedBy}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        item {
          Text(text = "Expected Patient Outcomes / Goals:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
          Spacer(modifier = Modifier.height(4.dp))
          carePlan.expectedOutcomes.forEach { goal ->
            Row(modifier = Modifier.padding(vertical = 2.dp)) {
              Text("✓ ", color = SageAccent, fontWeight = FontWeight.Bold)
              Text(goal, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            }
          }
        }
        item {
          Text(text = "Nursing Interventions with Rationales:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
          carePlan.interventions.forEachIndexed { i, itv ->
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = MaterialTheme.colorScheme.surfaceVariant,
              modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
            ) {
              Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("${i + 1}. ${itv.intervention}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                Text("Rationale: ${itv.rationale}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("Frequency: ${itv.frequency}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
              }
            }
          }
        }
        item {
          Surface(
            color = SageAccent.copy(alpha = 0.12f),
            shape = RoundedCornerShape(6.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(modifier = Modifier.padding(10.dp)) {
              Text("Clinical Evaluation:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = SageAccent)
              Text(carePlan.evaluation, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
          }
        }
      }
    }
  }
}

@Composable
fun DrugDetailDialog(drug: DrugInfo, onDismiss: () -> Unit) {
  Dialog(
    onDismissRequest = onDismiss,
    properties = DialogProperties(usePlatformDefaultWidth = false)
  ) {
    Card(
      modifier = Modifier
        .fillMaxWidth(0.94f)
        .widthIn(max = 560.dp)
        .heightIn(max = 680.dp),
      shape = RoundedCornerShape(16.dp),
      colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
      LazyColumn(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        item {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
          ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
              Text(drug.genericName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
              Text("Brands: ${drug.brandNames.joinToString(", ")}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(
              onClick = onDismiss,
              modifier = Modifier.minimumInteractiveComponentSize()
            ) {
              Icon(Icons.Default.Close, contentDescription = "Close")
            }
          }
        }
        item {
          Surface(
            color = SageAccent.copy(alpha = 0.14f),
            shape = RoundedCornerShape(4.dp)
          ) {
            Text(drug.classification, color = SageAccent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
          }
        }
        item {
          Text("Mechanism of Action:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
          Text(drug.mechanismOfAction, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        item {
          Text("Typical Adult Dosage & Routes:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
          Text("${drug.typicalAdultDosage} (${drug.administrationRoutes})", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        if (drug.blackBoxWarning != null) {
          item {
            Surface(
              color = RoseAlert.copy(alpha = 0.15f),
              shape = RoundedCornerShape(6.dp),
              modifier = Modifier.fillMaxWidth()
            ) {
              Column(modifier = Modifier.padding(8.dp)) {
                Text("FDA BLACK BOX WARNING:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = RoseAlert)
                Text(drug.blackBoxWarning, style = MaterialTheme.typography.bodyMedium, color = RoseAlert)
              }
            }
          }
        }
        item {
          Text("Critical Nursing Considerations:", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
          drug.nursingConsiderations.forEach { rule ->
            Row(modifier = Modifier.padding(vertical = 2.dp)) {
              Text("• ", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
              Text(rule, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
            }
          }
        }
      }
    }
  }
}
