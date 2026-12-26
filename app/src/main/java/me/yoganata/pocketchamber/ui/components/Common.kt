package me.yoganata.pocketchamber.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.runtime.LogLine
import me.yoganata.pocketchamber.runtime.LogSource
import me.yoganata.pocketchamber.ui.theme.AppShapes
import me.yoganata.pocketchamber.ui.theme.Dimens
import me.yoganata.pocketchamber.ui.theme.JetBrainsMono
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

@Composable
fun PrimaryButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
) {
  val colors = OpenChamberPalette.current
  Button(
    onClick = onClick,
    enabled = enabled,
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = Dimens.ButtonHeight),
    shape = AppShapes.Button,
    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    colors = ButtonDefaults.buttonColors(
      containerColor = colors.primary,
      contentColor = colors.primaryForeground,
      disabledContainerColor = colors.subtle,
      disabledContentColor = colors.mutedForeground,
    ),
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelLarge,
      textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
  }
}

@Composable
fun SecondaryButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
) {
  val colors = OpenChamberPalette.current
  OutlinedButton(
    onClick = onClick,
    enabled = enabled,
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = Dimens.ButtonHeight),
    shape = AppShapes.Secondary,
    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    border = BorderStroke(1.dp, if (enabled) colors.mutedForeground else colors.border),
    colors = ButtonDefaults.outlinedButtonColors(
      containerColor = Color.Transparent,
      contentColor = colors.foreground,
      disabledContainerColor = Color.Transparent,
      disabledContentColor = colors.mutedForeground,
    ),
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelLarge,
      textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
  }
}

@Composable
fun QuietButton(
  text: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
) {
  val colors = OpenChamberPalette.current
  TextButton(
    onClick = onClick,
    enabled = enabled,
    modifier = modifier.heightIn(min = Dimens.MinTouch),
    shape = AppShapes.Secondary,
    colors = ButtonDefaults.textButtonColors(
      contentColor = colors.primary,
      disabledContentColor = colors.mutedForeground,
    ),
  ) {
    Text(text = text, style = MaterialTheme.typography.labelLarge)
  }
}

@Composable
fun AppCard(
  modifier: Modifier = Modifier,
  color: Color? = null,
  borderColor: Color? = null,
  content: @Composable () -> Unit,
) {
  val colors = OpenChamberPalette.current
  Surface(
    color = color ?: colors.elevated,
    shape = AppShapes.Card,
    border = BorderStroke(1.dp, borderColor ?: colors.border),
    modifier = modifier.fillMaxWidth(),
  ) {
    Box(
      modifier = Modifier
        .fillMaxWidth()
        .padding(20.dp),
    ) {
      content()
    }
  }
}

@Composable
fun AgentShellWarningCard(modifier: Modifier = Modifier) {
  val colors = OpenChamberPalette.current
  AppCard(modifier = modifier, borderColor = colors.warning) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(
        text = stringResource(R.string.agent_shell_warning_title),
        style = MaterialTheme.typography.titleSmall,
        color = colors.foreground,
      )
      Text(
        text = stringResource(R.string.agent_shell_warning_body),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.mutedForeground,
      )
    }
  }
}

@Composable
fun StatusChip(
  label: String,
  modifier: Modifier = Modifier,
  dotColor: Color? = null,
) {
  val colors = OpenChamberPalette.current
  Surface(
    color = colors.subtle,
    shape = AppShapes.Chip,
    border = BorderStroke(1.dp, colors.border),
    modifier = modifier,
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      if (dotColor != null) {
        Box(
          modifier = Modifier
            .size(8.dp)
            .background(dotColor, CircleShape),
        )
      }
      Text(
        text = label,
        style = MaterialTheme.typography.labelMedium,
        color = colors.foreground,
      )
    }
  }
}

@Composable
fun TopBar(
  title: String,
  onBack: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = OpenChamberPalette.current
  val backDescription = stringResource(R.string.back)
  Row(
    modifier = modifier
      .fillMaxWidth()
      .heightIn(min = 56.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    IconButton(
      onClick = onBack,
      modifier = Modifier
        .size(Dimens.MinTouch)
        .semantics { contentDescription = backDescription },
    ) {
      BackGlyph(color = colors.foreground)
    }
    Spacer(Modifier.width(4.dp))
    Text(
      text = title,
      style = MaterialTheme.typography.headlineSmall,
      color = colors.foreground,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.weight(1f),
    )
  }
}

@Composable
fun LogLinesView(
  logs: List<LogLine>,
  emptyText: String,
  modifier: Modifier = Modifier,
  autoScroll: Boolean = true,
) {
  val colors = OpenChamberPalette.current
  val listState = rememberLazyListState()
  LaunchedEffect(logs.size, autoScroll) {
    if (autoScroll && logs.isNotEmpty()) {
      listState.scrollToItem(logs.lastIndex)
    }
  }
  if (logs.isEmpty()) {
    Box(
      modifier = modifier
        .fillMaxSize()
        .padding(16.dp),
      contentAlignment = Alignment.CenterStart,
    ) {
      Text(
        text = emptyText,
        style = MaterialTheme.typography.bodySmall,
        color = colors.mutedForeground,
      )
    }
  } else {
    LazyColumn(
      state = listState,
      modifier = modifier
        .fillMaxSize()
        .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
      itemsIndexed(logs) { _, line ->
        val lineColor = when (line.source) {
          LogSource.STDOUT -> colors.syntaxForeground
          LogSource.STDERR -> colors.error
          LogSource.SYSTEM -> colors.mutedForeground
        }
        Text(
          text = line.render(),
          color = lineColor,
          fontFamily = JetBrainsMono,
          fontSize = 11.sp,
          lineHeight = 16.sp,
          modifier = Modifier.padding(vertical = 1.dp),
        )
      }
    }
  }
}

@Composable
fun LogPanel(
  logs: List<LogLine>,
  emptyText: String,
  modifier: Modifier = Modifier,
  autoScroll: Boolean = true,
) {
  val colors = OpenChamberPalette.current
  Surface(
    color = colors.syntaxBackground,
    shape = AppShapes.Card,
    border = BorderStroke(1.dp, colors.border),
    modifier = modifier.fillMaxWidth(),
  ) {
    LogLinesView(logs = logs, emptyText = emptyText, autoScroll = autoScroll)
  }
}

@Composable
fun SectionHeading(
  text: String,
  modifier: Modifier = Modifier,
) {
  val colors = OpenChamberPalette.current
  Text(
    text = text,
    style = MaterialTheme.typography.titleMedium,
    color = colors.foreground,
    modifier = modifier,
  )
}

@Composable
fun SupportingText(
  text: String,
  modifier: Modifier = Modifier,
) {
  val colors = OpenChamberPalette.current
  Text(
    text = text,
    style = MaterialTheme.typography.bodyMedium,
    color = colors.mutedForeground,
    modifier = modifier,
  )
}

@Composable
fun fieldColors(): TextFieldColors {
  val colors = OpenChamberPalette.current
  return OutlinedTextFieldDefaults.colors(
    focusedTextColor = colors.foreground,
    unfocusedTextColor = colors.foreground,
    disabledTextColor = colors.mutedForeground,
    errorTextColor = colors.foreground,
    focusedContainerColor = Color.Transparent,
    unfocusedContainerColor = Color.Transparent,
    disabledContainerColor = Color.Transparent,
    errorContainerColor = Color.Transparent,
    cursorColor = colors.primary,
    errorCursorColor = colors.error,
    focusedBorderColor = colors.primary,
    unfocusedBorderColor = colors.mutedForeground,
    disabledBorderColor = colors.border,
    errorBorderColor = colors.error,
    focusedLabelColor = colors.primary,
    unfocusedLabelColor = colors.mutedForeground,
    disabledLabelColor = colors.mutedForeground,
    errorLabelColor = colors.error,
    focusedPlaceholderColor = colors.mutedForeground,
    unfocusedPlaceholderColor = colors.mutedForeground,
    focusedSupportingTextColor = colors.mutedForeground,
    unfocusedSupportingTextColor = colors.mutedForeground,
    errorSupportingTextColor = colors.error,
  )
}

@Composable
fun PillDot(color: Color, modifier: Modifier = Modifier, size: Int = 8) {
  Box(
    modifier = modifier
      .size(size.dp)
      .background(color, CircleShape),
  )
}

@Composable
fun ConfirmDialog(
  title: String,
  body: String,
  confirmLabel: String,
  dismissLabel: String,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  destructive: Boolean = false,
) {
  val colors = OpenChamberPalette.current
  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = colors.elevated,
    shape = AppShapes.Card,
    title = {
      Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = colors.foreground,
      )
    },
    text = {
      Text(
        text = body,
        style = MaterialTheme.typography.bodyMedium,
        color = colors.mutedForeground,
      )
    },
    confirmButton = {
      TextButton(
        onClick = onConfirm,
        modifier = Modifier.heightIn(min = Dimens.MinTouch),
        colors = ButtonDefaults.textButtonColors(
          contentColor = if (destructive) colors.error else colors.primary,
        ),
      ) {
        Text(text = confirmLabel, style = MaterialTheme.typography.labelLarge)
      }
    },
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.heightIn(min = Dimens.MinTouch),
        colors = ButtonDefaults.textButtonColors(contentColor = colors.mutedForeground),
      ) {
        Text(text = dismissLabel, style = MaterialTheme.typography.labelLarge)
      }
    },
  )
}

@Composable
fun DividerLine(modifier: Modifier = Modifier) {
  val colors = OpenChamberPalette.current
  Box(
    modifier = modifier
      .fillMaxWidth()
      .height(1.dp)
      .background(colors.border),
  )
}
