package me.yoganata.pocketchamber.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.yoganata.pocketchamber.R
import me.yoganata.pocketchamber.ui.components.AgentShellWarningCard
import me.yoganata.pocketchamber.ui.components.AppCard
import me.yoganata.pocketchamber.ui.components.DividerLine
import me.yoganata.pocketchamber.ui.components.Logo
import me.yoganata.pocketchamber.ui.components.PrimaryButton
import me.yoganata.pocketchamber.ui.components.QuietButton
import me.yoganata.pocketchamber.ui.components.SectionHeading
import me.yoganata.pocketchamber.ui.components.SecondaryButton
import me.yoganata.pocketchamber.ui.components.fieldColors
import me.yoganata.pocketchamber.ui.theme.AppShapes
import me.yoganata.pocketchamber.ui.theme.JetBrainsMono
import me.yoganata.pocketchamber.ui.theme.OpenChamberPalette

private val SHA256_PATTERN = Regex("^[0-9a-fA-F]{64}$")

@Composable
fun WelcomeScreen(
  onSetup: () -> Unit,
  onInstallCustomRuntime: (String, String) -> Unit,
) {
  val colors = OpenChamberPalette.current
  var showCustomSheet by rememberSaveable { mutableStateOf(false) }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .background(colors.background)
      .systemBarsPadding()
      .verticalScroll(rememberScrollState())
      .padding(horizontal = 20.dp),
  ) {
    Spacer(Modifier.height(16.dp))
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Logo(size = 38.dp, cornerRadius = 12.dp, contentDescription = null)
      Text(
        text = stringResource(R.string.app_name),
        style = MaterialTheme.typography.titleMedium,
        color = colors.foreground,
      )
    }
    Spacer(Modifier.height(26.dp))
    Logo(size = 124.dp, contentDescription = stringResource(R.string.logo_content_description))
    Spacer(Modifier.height(22.dp))
    Text(
      text = stringResource(R.string.welcome_title),
      style = MaterialTheme.typography.headlineLarge,
      color = colors.foreground,
    )
    Spacer(Modifier.height(10.dp))
    Text(
      text = stringResource(R.string.welcome_body),
      style = MaterialTheme.typography.bodyLarge,
      color = colors.mutedForeground,
    )
    Spacer(Modifier.height(18.dp))
    AgentShellWarningCard()
    Spacer(Modifier.height(24.dp))
    SectionHeading(text = stringResource(R.string.welcome_before_you_start))
    Spacer(Modifier.height(10.dp))
    AppCard {
      Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        WelcomeFact(
          title = stringResource(R.string.welcome_models_title),
          body = stringResource(R.string.welcome_models_body),
        )
        DividerLine()
        WelcomeFact(
          title = stringResource(R.string.welcome_storage_title),
          body = stringResource(R.string.welcome_storage_body),
        )
        DividerLine()
        WelcomeFact(
          title = stringResource(R.string.welcome_notifications_title),
          body = stringResource(R.string.welcome_notifications_body),
        )
      }
    }
    Spacer(Modifier.height(24.dp))
    PrimaryButton(text = stringResource(R.string.welcome_setup), onClick = onSetup)
    Spacer(Modifier.height(6.dp))
    QuietButton(
      text = stringResource(R.string.welcome_custom_url),
      onClick = { showCustomSheet = true },
      modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(24.dp))
  }

  if (showCustomSheet) {
    CustomRuntimeSheet(
      onDismiss = { showCustomSheet = false },
      onInstall = { url, sha256 ->
        showCustomSheet = false
        onInstallCustomRuntime(url, sha256)
      },
    )
  }
}

@Composable
private fun WelcomeFact(title: String, body: String) {
  val colors = OpenChamberPalette.current
  Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
    Text(
      text = title,
      style = MaterialTheme.typography.titleSmall,
      color = colors.foreground,
    )
    Text(
      text = body,
      style = MaterialTheme.typography.bodyMedium,
      color = colors.mutedForeground,
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomRuntimeSheet(
  onDismiss: () -> Unit,
  onInstall: (String, String) -> Unit,
) {
  val colors = OpenChamberPalette.current
  var url by rememberSaveable { mutableStateOf("") }
  var sha256 by rememberSaveable { mutableStateOf("") }
  var error by rememberSaveable { mutableStateOf<String?>(null) }
  val invalidUrl = stringResource(R.string.custom_invalid_url)
  val invalidSha = stringResource(R.string.custom_invalid_sha)

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    shape = AppShapes.Sheet,
    containerColor = colors.background,
    contentColor = colors.foreground,
    contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    dragHandle = { BottomSheetDefaults.DragHandle(color = colors.mutedForeground) },
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .imePadding()
        .verticalScroll(rememberScrollState())
        .navigationBarsPadding()
        .padding(horizontal = 20.dp)
        .padding(bottom = 24.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Text(
        text = stringResource(R.string.custom_title),
        style = MaterialTheme.typography.headlineSmall,
        color = colors.foreground,
      )
      Text(
        text = stringResource(R.string.custom_body),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.mutedForeground,
      )
      OutlinedTextField(
        value = url,
        onValueChange = {
          url = it
          error = null
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.custom_url_label)) },
        placeholder = { Text(stringResource(R.string.custom_url_placeholder)) },
        singleLine = true,
        shape = AppShapes.Field,
        colors = fieldColors(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
      )
      OutlinedTextField(
        value = sha256,
        onValueChange = {
          sha256 = it
          error = null
        },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.custom_sha_label)) },
        placeholder = { Text(stringResource(R.string.custom_sha_placeholder)) },
        singleLine = true,
        shape = AppShapes.Field,
        colors = fieldColors(),
        textStyle = MaterialTheme.typography.bodyMedium.copy(
          fontFamily = JetBrainsMono,
          fontSize = 13.sp,
        ),
        keyboardOptions = KeyboardOptions(
          keyboardType = KeyboardType.Ascii,
          capitalization = KeyboardCapitalization.None,
        ),
      )
      error?.let { message ->
        Text(
          text = message,
          style = MaterialTheme.typography.bodySmall,
          color = colors.error,
        )
      }
      PrimaryButton(
        text = stringResource(R.string.custom_install),
        onClick = {
          val trimmedUrl = url.trim()
          val trimmedSha = sha256.trim()
          val parsed = runCatching { java.net.URI(trimmedUrl) }.getOrNull()
          val urlOk = parsed != null &&
            parsed.scheme.equals("https", ignoreCase = true) &&
            !parsed.host.isNullOrBlank() &&
            parsed.rawUserInfo == null
          when {
            !urlOk -> error = invalidUrl
            !SHA256_PATTERN.matches(trimmedSha) -> error = invalidSha
            else -> onInstall(trimmedUrl, trimmedSha)
          }
        },
      )
      SecondaryButton(
        text = stringResource(R.string.cancel),
        onClick = onDismiss,
      )
    }
  }
}
