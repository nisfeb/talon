package io.nisfeb.talon.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.nisfeb.talon.util.Problem

/** [problem] said in words as an [ErrorCard], its error whole behind Details. */
@Composable
fun ProblemLine(problem: Problem) = ErrorCard(problem, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
