package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.NursingViewModel
import com.example.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun McqActiveScreen(
  subject: String,
  viewModel: NursingViewModel,
  onBackClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  val questions by viewModel.quizQuestions.collectAsState()
  val currentIndex by viewModel.quizCurrentIndex.collectAsState()
  val selectedAnswers by viewModel.userSelectedAnswers.collectAsState()
  val showExplanation by viewModel.showInstantExplanation.collectAsState()

  if (questions.isEmpty()) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      Text("No questions available for this subject.")
    }
    return
  }

  val currentQuestion = questions[currentIndex]
  val selectedOption = selectedAnswers[currentQuestion.id]
  val isAnswered = selectedOption != null

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              "NCLEX Practice Quiz",
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              subject,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
        },
        navigationIcon = {
          IconButton(onClick = onBackClick) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Exit Quiz")
          }
        },
        actions = {
          Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.padding(end = 12.dp)
          ) {
            Text(
              text = "${currentIndex + 1} / ${questions.size}",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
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
      // Progress Bar
      LinearProgressIndicator(
        progress = { (currentIndex + 1).toFloat() / questions.size.toFloat() },
        modifier = Modifier.fillMaxWidth().height(4.dp),
        color = MaterialTheme.colorScheme.primary,
        trackColor = MaterialTheme.colorScheme.primaryContainer
      )

      LazyColumn(
        modifier = Modifier
          .weight(1f)
          .fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
      ) {
        // Question Card
        item {
          Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
          ) {
            Column(modifier = Modifier.padding(18.dp)) {
              FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(6.dp)
              ) {
                Surface(
                  color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                  shape = RoundedCornerShape(4.dp)
                ) {
                  Text(
                    text = "Question ${currentIndex + 1}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                  )
                }

                Surface(
                  color = AmberAlert.copy(alpha = 0.14f),
                  shape = RoundedCornerShape(4.dp)
                ) {
                  Text(
                    text = "${currentQuestion.difficulty} Difficulty",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = AmberAlert,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                  )
                }
              }

              Spacer(modifier = Modifier.height(12.dp))

              Text(
                text = currentQuestion.question,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                lineHeight = 24.sp
              )
            }
          }
        }

        // 4 Options
        itemsIndexed(currentQuestion.options) { index, optionText ->
          val isSelected = selectedOption == index
          val isCorrect = index == currentQuestion.correctOptionIndex

          val (borderColor, containerColor, textColor) = when {
            isAnswered && isCorrect -> Triple(SageAccent, SageAccent.copy(alpha = 0.12f), SageAccent)
            isAnswered && isSelected && !isCorrect -> Triple(RoseAlert, RoseAlert.copy(alpha = 0.12f), RoseAlert)
            isSelected -> Triple(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
            else -> Triple(MaterialTheme.colorScheme.outlineVariant, MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.onSurface)
          }

          val optionLetter = when (index) {
            0 -> "A"
            1 -> "B"
            2 -> "C"
            else -> "D"
          }

          Card(
            modifier = Modifier
              .fillMaxWidth()
              .clip(RoundedCornerShape(12.dp))
              .clickable { viewModel.selectAnswer(currentQuestion.id, index) }
              .testTag("quiz_option_${index}"),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = containerColor),
            border = CardDefaults.outlinedCardBorder().copy(brush = androidx.compose.ui.graphics.SolidColor(borderColor))
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              Box(
                modifier = Modifier
                  .size(32.dp)
                  .clip(CircleShape)
                  .background(if (isSelected || (isAnswered && isCorrect)) borderColor else MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center
              ) {
                Text(
                  text = optionLetter,
                  fontWeight = FontWeight.Bold,
                  color = if (isSelected || (isAnswered && isCorrect)) Color.White else MaterialTheme.colorScheme.onSurface
                )
              }

              Spacer(modifier = Modifier.width(12.dp))

              Text(
                text = optionText,
                style = MaterialTheme.typography.bodyMedium,
                color = textColor,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.weight(1f)
              )

              if (isAnswered) {
                if (isCorrect) {
                  Icon(Icons.Default.CheckCircle, contentDescription = "Correct", tint = SageAccent)
                } else if (isSelected) {
                  Icon(Icons.Default.Cancel, contentDescription = "Incorrect", tint = RoseAlert)
                }
              }
            }
          }
        }

        // Clinical Explanation & Rationale Card (Shown immediately upon answering)
        if (isAnswered && showExplanation) {
          item {
            Card(
              shape = RoundedCornerShape(12.dp),
              colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
              border = CardDefaults.outlinedCardBorder()
            ) {
              Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                  Icon(
                    imageVector = if (selectedOption == currentQuestion.correctOptionIndex) Icons.Default.CheckCircle else Icons.Default.Info,
                    contentDescription = null,
                    tint = if (selectedOption == currentQuestion.correctOptionIndex) SageAccent else AmberAlert,
                    modifier = Modifier.size(20.dp)
                  )
                  Spacer(modifier = Modifier.width(8.dp))
                  Text(
                    text = "Clinical Rationale & Explanation:",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                  )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                  text = currentQuestion.explanation,
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurface,
                  lineHeight = 20.sp
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                  text = "Reference: ${currentQuestion.textbookReference}",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.outline
                )
              }
            }
          }
        }
      }

      // Bottom Navigation Toolbar
      Surface(
        modifier = Modifier
          .fillMaxWidth()
          .navigationBarsPadding(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 3.dp
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          verticalAlignment = Alignment.CenterVertically
        ) {
          OutlinedButton(
            onClick = { viewModel.previousQuestion() },
            enabled = currentIndex > 0,
            modifier = Modifier
              .weight(1f)
              .defaultMinSize(minHeight = 48.dp),
            shape = RoundedCornerShape(8.dp)
          ) {
            Text("Previous", maxLines = 1, textAlign = TextAlign.Center)
          }

          if (currentIndex < questions.size - 1) {
            Button(
              onClick = { viewModel.nextQuestion() },
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp),
              shape = RoundedCornerShape(8.dp),
              colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
            ) {
              Text("Next Question", maxLines = 2, textAlign = TextAlign.Center)
            }
          } else {
            Button(
              onClick = { viewModel.finishQuiz(subject) },
              modifier = Modifier
                .weight(1f)
                .defaultMinSize(minHeight = 48.dp),
              shape = RoundedCornerShape(8.dp),
              colors = ButtonDefaults.buttonColors(containerColor = SageAccent)
            ) {
              Text("Submit & Score", fontWeight = FontWeight.Bold, maxLines = 2, textAlign = TextAlign.Center)
            }
          }
        }
      }
    }
  }
}

@Composable
fun QuizResultScreen(
  subject: String,
  total: Int,
  correct: Int,
  answers: Map<String, Int>,
  viewModel: NursingViewModel,
  onBackToStudy: () -> Unit,
  onRetake: () -> Unit,
  modifier: Modifier = Modifier
) {
  val questions by viewModel.quizQuestions.collectAsState()
  val percent = ((correct.toFloat() / total.coerceAtLeast(1).toFloat()) * 100).toInt()
  val isPassed = percent >= 75

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .background(MaterialTheme.colorScheme.background),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp)
  ) {
    item {
      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
      ) {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
          horizontalAlignment = Alignment.CenterHorizontally
        ) {
          Box(
            modifier = Modifier
              .size(90.dp)
              .clip(CircleShape)
              .background(if (isPassed) SageAccent.copy(alpha = 0.15f) else RoseAlert.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center
          ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
              Text(
                text = "$percent%",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = if (isPassed) SageAccent else RoseAlert
              )
              Text(
                text = if (isPassed) "PASSED" else "REVIEW",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (isPassed) SageAccent else RoseAlert
              )
            }
          }

          Spacer(modifier = Modifier.height(14.dp))

          Text(
            text = if (isPassed) "Excellent Clinical Acumen!" else "Study & Review Recommended",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
          )

          Spacer(modifier = Modifier.height(4.dp))

          Text(
            text = "You answered $correct out of $total questions correctly in $subject.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )

          Spacer(modifier = Modifier.height(18.dp))

          BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth < 320.dp) {
              Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                OutlinedButton(
                  onClick = onRetake,
                  modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                  shape = RoundedCornerShape(8.dp)
                ) {
                  Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Retake Quiz", maxLines = 2, textAlign = TextAlign.Center)
                }
                Button(
                  onClick = onBackToStudy,
                  modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp),
                  shape = RoundedCornerShape(8.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                ) {
                  Text("Back to Study", maxLines = 2, textAlign = TextAlign.Center)
                }
              }
            } else {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
              ) {
                OutlinedButton(
                  onClick = onRetake,
                  modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                  shape = RoundedCornerShape(8.dp)
                ) {
                  Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text("Retake Quiz", maxLines = 2, textAlign = TextAlign.Center)
                }

                Button(
                  onClick = onBackToStudy,
                  modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                  shape = RoundedCornerShape(8.dp),
                  colors = ButtonDefaults.buttonColors(containerColor = TealPrimary)
                ) {
                  Text("Back to Study", maxLines = 2, textAlign = TextAlign.Center)
                }
              }
            }
          }
        }
      }
    }

    item {
      Text(
        text = "Detailed Clinical Review",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold
      )
    }

    itemsIndexed(questions) { idx, q ->
      val userAns = answers[q.id]
      val isCorrect = userAns == q.correctOptionIndex

      Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = CardDefaults.outlinedCardBorder()
      ) {
        Column(modifier = Modifier.padding(14.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = "Question ${idx + 1}",
              style = MaterialTheme.typography.labelMedium,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.primary,
              modifier = Modifier.weight(1f)
            )
            Text(
              text = if (isCorrect) "Correct (+1)" else "Incorrect (0)",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = if (isCorrect) SageAccent else RoseAlert
            )
          }

          Spacer(modifier = Modifier.height(6.dp))

          Text(
            text = q.question,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
          )

          Spacer(modifier = Modifier.height(6.dp))

          Text(
            text = "Correct Answer: ${q.options.getOrNull(q.correctOptionIndex)}",
            style = MaterialTheme.typography.bodyMedium,
            color = SageAccent,
            fontWeight = FontWeight.Bold
          )

          if (!isCorrect && userAns != null) {
            Text(
              text = "Your Answer: ${q.options.getOrNull(userAns)}",
              style = MaterialTheme.typography.bodyMedium,
              color = RoseAlert
            )
          }

          Spacer(modifier = Modifier.height(4.dp))

          Text(
            text = "Rationale: ${q.explanation}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
      }
    }
  }
}
