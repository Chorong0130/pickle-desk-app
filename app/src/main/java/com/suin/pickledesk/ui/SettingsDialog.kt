package com.suin.pickledesk.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.BuildConfig
import com.suin.pickledesk.R
import com.suin.pickledesk.data.DataSource
import com.suin.pickledesk.data.Prefs
import com.suin.pickledesk.data.SpotifyAuthStatus
import com.suin.pickledesk.data.SpotifyConnection
import com.suin.pickledesk.data.StatusSnapshot
import com.suin.pickledesk.data.UpdateState

private fun isValidStatusUrl(
  value: String
): Boolean {
  return try {
    Prefs.normalizeStatusUrl(value)
    true

  } catch (e: Exception) {
    false
  }
}

@Composable
fun SettingsDialog(
  currentUrl: String,
  snapshot: StatusSnapshot,
  refreshing: Boolean,
  notificationAccess: Boolean,
  spotifyAuthStatus: SpotifyAuthStatus,
  spotifyClientId: String,
  transitSubwayApiKey: String,
  transitPublicApiKey: String,
  onOpenNotificationSettings: () -> Unit,
  onSpotifyLogin: (String) -> Unit,
  onSpotifyDisconnect: () -> Unit,
  onSave: (String, String, String, String) -> Unit,
  onRefresh: () -> Unit,
  onDismiss: () -> Unit,
  updateState: UpdateState,
  onCheckUpdate: () -> Unit,
  onUpdateAction: () -> Unit
) {
  val context = LocalContext.current

  val prefs = remember(context) {
    Prefs(context)
  }

  var urlInput by remember(currentUrl) {
    mutableStateOf(currentUrl)
  }

  var tokenInput by remember(prefs) {
    mutableStateOf(prefs.apiToken)
  }

  var clientIdInput by remember(spotifyClientId) {
    mutableStateOf(spotifyClientId)
  }

  var seoulKeyInput by remember(transitSubwayApiKey) {
    mutableStateOf(transitSubwayApiKey)
  }

  var publicKeyInput by remember(transitPublicApiKey) {
    mutableStateOf(transitPublicApiKey)
  }

  var nightEnabled by remember { mutableStateOf(prefs.nightModeEnabled) }
  var nightStart by remember { mutableStateOf(prefs.nightModeStart) }
  var nightEnd by remember { mutableStateOf(prefs.nightModeEnd) }
  val validNight = nightMinutes(nightStart) != null && nightMinutes(nightEnd) != null
  val siren = remember(context) { com.suin.pickledesk.data.WakeAlarmSiren(context) }
  var testing by remember { mutableStateOf(false) }
  var sirenError by remember { mutableStateOf(false) }
  DisposableEffect(siren) { onDispose { siren.stop() } }
  LaunchedEffect(testing) {
    if (testing) {
      try { siren.start(); delay(3000L) }
      catch (e: kotlinx.coroutines.CancellationException) { throw e }
      catch (e: Exception) { sirenError = true }
      finally { siren.stop(); testing = false }
    }
  }
  val validUrl = isValidStatusUrl(urlInput)

  val sourceText = when (snapshot.source) {
    DataSource.REMOTE ->
      stringResource(R.string.source_remote)

    DataSource.CACHE ->
      stringResource(R.string.source_cache)

    DataSource.BUILT_IN ->
      stringResource(R.string.source_builtin)
  }

  val spotifyConnected =
    spotifyAuthStatus.connection ==
      SpotifyConnection.CONNECTED

  val spotifyStatusText = stringResource(
    when (spotifyAuthStatus.connection) {
      SpotifyConnection.CONNECTED ->
        R.string.settings_spotify_connected

      SpotifyConnection.CONNECTING ->
        R.string.settings_spotify_connecting

      SpotifyConnection.ERROR ->
        R.string.settings_spotify_error

      SpotifyConnection.DISCONNECTED ->
        R.string.settings_spotify_disconnected
    }
  )

  val spotifyStatusColor = when (
    spotifyAuthStatus.connection
  ) {
    SpotifyConnection.CONNECTED ->
      DeskColors.Green

    SpotifyConnection.CONNECTING ->
      DeskColors.Blue

    SpotifyConnection.ERROR ->
      DeskColors.Yellow

    SpotifyConnection.DISCONNECTED ->
      DeskColors.TextSecondary
  }

  AlertDialog(
    onDismissRequest = onDismiss,

    containerColor = DeskColors.Surface,

    title = {
      Text(
        text = stringResource(
          R.string.settings_title
        ),
        color = DeskColors.TextPrimary
      )
    },

    text = {
      Column(
        modifier = Modifier.verticalScroll(
          rememberScrollState()
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Text("야간 수면 모드", color = DeskColors.TextPrimary, fontSize = 16.sp)
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
          Text("야간 수면 모드 사용", modifier = Modifier.weight(1f), color = DeskColors.TextPrimary)
          Switch(checked = nightEnabled, onCheckedChange = { nightEnabled = it })
        }
        OutlinedTextField(value = nightStart, onValueChange = { nightStart = it }, label = { Text("시작 시각 (HH:mm)") }, isError = nightMinutes(nightStart) == null, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = nightEnd, onValueChange = { nightEnd = it }, label = { Text("종료 시각 (HH:mm)") }, isError = nightMinutes(nightEnd) == null, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = { sirenError = false; testing = true }, enabled = !testing) { Text(if (testing) "테스트 중…" else "경보음 테스트(3초)") }
        if (sirenError) Text("경보음 재생 실패", color = DeskColors.Red)
        HorizontalDivider(color = DeskColors.Border)
        Text(
          text = stringResource(
            R.string.settings_url_description
          ),
          color = DeskColors.TextSecondary,
          fontSize = 13.sp
        )

        OutlinedTextField(
          value = urlInput,

          onValueChange = {
            urlInput = it
          },

          modifier = Modifier.fillMaxWidth(),

          label = {
            Text(
              stringResource(
                R.string.settings_url_label
              )
            )
          },

          isError = !validUrl,

          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri
          ),

          minLines = 2,
          maxLines = 4,

          supportingText = {
            Text(
              text = stringResource(
                if (validUrl) {
                  R.string.settings_url_hint
                } else {
                  R.string.settings_url_error
                }
              )
            )
          }
        )

        OutlinedTextField(
          value = tokenInput,

          onValueChange = {
            tokenInput = it
          },

          modifier = Modifier.fillMaxWidth(),

          label = {
            Text("API 토큰")
          },

          singleLine = true,

          visualTransformation =
            PasswordVisualTransformation(),

          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password
          ),

          supportingText = {
            Text(
              "비워 두면 기본 API 토큰을 사용합니다."
            )
          }
        )

        TextButton(
          onClick = {
            urlInput = Prefs.DEFAULT_STATUS_URL
          }
        ) {
          Text(
            stringResource(
              R.string.settings_restore_default
            )
          )
        }

        HorizontalDivider(
          color = DeskColors.Border
        )

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween
        ) {
          Text(
            text = stringResource(
              R.string.settings_data_source
            ),
            color = DeskColors.TextSecondary
          )

          Text(
            text = sourceText,
            color = when (snapshot.source) {
              DataSource.REMOTE ->
                DeskColors.Green

              DataSource.CACHE ->
                DeskColors.Yellow

              DataSource.BUILT_IN ->
                DeskColors.TextSecondary
            }
          )
        }

        Text(
          text = stringResource(
            R.string.last_refresh_format,
            lastRefreshText(snapshot)
          ),
          color = DeskColors.TextSecondary,
          fontSize = 13.sp
        )

        OutlinedButton(
          onClick = onRefresh,
          enabled = !refreshing,
          modifier = Modifier.fillMaxWidth()
        ) {
          Text(
            stringResource(
              if (refreshing) {
                R.string.refreshing
              } else {
                R.string.settings_refresh_now
              }
            )
          )
        }

        Text(
          text = stringResource(
            R.string.settings_refresh_description
          ),
          color = DeskColors.TextSecondary,
          fontSize = 11.sp
        )

        // ---------------------------------------------
        // Local device playback
        // ---------------------------------------------

        HorizontalDivider(
          color = DeskColors.Border
        )

        Text(
          text = stringResource(
            R.string.settings_notification_title
          ),
          color = DeskColors.TextPrimary,
          fontSize = 14.sp
        )

        Text(
          text = stringResource(
            R.string.settings_notification_description
          ),
          color = DeskColors.TextSecondary,
          fontSize = 11.sp
        )

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween
        ) {
          Text(
            text = "알림 접근 권한",
            color = DeskColors.TextSecondary,
            fontSize = 13.sp
          )

          Text(
            text = stringResource(
              if (notificationAccess) {
                R.string
                  .settings_notification_granted
              } else {
                R.string
                  .settings_notification_denied
              }
            ),
            color = if (notificationAccess) {
              DeskColors.Green
            } else {
              DeskColors.Yellow
            },
            fontSize = 13.sp
          )
        }

        OutlinedButton(
          onClick = onOpenNotificationSettings,
          modifier = Modifier.fillMaxWidth()
        ) {
          Text(
            text = stringResource(
              R.string.settings_notification_open
            )
          )
        }

        // ---------------------------------------------
        // Spotify
        // ---------------------------------------------

        HorizontalDivider(
          color = DeskColors.Border
        )

        Text(
          text = stringResource(
            R.string.settings_spotify_title
          ),
          color = DeskColors.TextPrimary,
          fontSize = 14.sp
        )

        Text(
          text = stringResource(
            R.string.settings_spotify_description
          ),
          color = DeskColors.TextSecondary,
          fontSize = 11.sp
        )

        Text(
          text = stringResource(
            R.string.settings_spotify_redirect
          ),
          color = DeskColors.Blue,
          fontSize = 11.sp,
          fontFamily = FontFamily.Monospace
        )

        OutlinedTextField(
          value = clientIdInput,

          onValueChange = {
            clientIdInput = it
          },

          modifier = Modifier.fillMaxWidth(),

          label = {
            Text(
              stringResource(
                R.string
                  .settings_spotify_client_id_label
              )
            )
          },

          singleLine = true,

          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Text
          )
        )

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment =
            androidx.compose.ui.Alignment
              .CenterVertically
        ) {
          Text(
            text = "연결 상태",
            color = DeskColors.TextSecondary,
            fontSize = 13.sp
          )

          Text(
            text = spotifyStatusText,
            color = spotifyStatusColor,
            fontSize = 13.sp
          )
        }

        if (spotifyConnected) {
          OutlinedButton(
            onClick = onSpotifyDisconnect,
            modifier = Modifier.fillMaxWidth()
          ) {
            Text(
              text = stringResource(
                R.string
                  .settings_spotify_disconnect
              ),
              color = DeskColors.Red
            )
          }
        } else {
          Button(
            onClick = {
              onSpotifyLogin(
                clientIdInput.trim()
              )
            },
            enabled = clientIdInput.isNotBlank() ||
                BuildConfig.DEFAULT_SPOTIFY_CLIENT_ID.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
          ) {
            Text(
              text = stringResource(
                R.string.settings_spotify_login
              )
            )
          }
        }

        // ---------------------------------------------
        // Transit realtime API keys
        // ---------------------------------------------

        HorizontalDivider(
          color = DeskColors.Border
        )

        Text(
          text = "대중교통 실시간 API 키",
          color = DeskColors.TextPrimary,
          fontSize = 14.sp
        )

        Text(
          text = "서울 열린데이터광장의 실시간 지하철 " +
            "인증키와 공공데이터포털(data.go.kr) " +
            "인증키(서울 버스·TAGO 공용)를 넣으면 " +
            "실시간 도착이 표시됩니다. 비워 두면 " +
            "빌드에 포함된 기본 키를 사용합니다.",
          color = DeskColors.TextSecondary,
          fontSize = 11.sp
        )

        OutlinedTextField(
          value = seoulKeyInput,

          onValueChange = {
            seoulKeyInput = it
          },

          modifier = Modifier.fillMaxWidth(),

          label = {
            Text("서울 지하철 인증키")
          },

          singleLine = true,

          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Text
          )
        )

        OutlinedTextField(
          value = publicKeyInput,

          onValueChange = {
            publicKeyInput = it
          },

          modifier = Modifier.fillMaxWidth(),

          label = {
            Text("공공데이터포털 serviceKey")
          },

          singleLine = true,

          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Text
          )
        )

        HorizontalDivider(color = DeskColors.Border)

        Text(
          text = stringResource(
            R.string.update_section_title
          ),
          color = DeskColors.TextPrimary,
          fontSize = 16.sp
        )

        Text(
          text = stringResource(
            R.string.update_current_version,
            BuildConfig.VERSION_NAME
          ),
          color = DeskColors.TextSecondary,
          fontSize = 13.sp
        )

        OutlinedButton(
          onClick = onCheckUpdate,
          enabled =
            updateState !is UpdateState.Checking &&
              updateState !is UpdateState.Downloading,
          modifier = Modifier.fillMaxWidth()
        ) {
          Text(
            text = stringResource(
              if (updateState is UpdateState.Checking) {
                R.string.update_checking
              } else {
                R.string.update_check
              }
            )
          )
        }

        UpdateBanner(
          state = updateState,
          onAction = onUpdateAction,
          showStatus = true
        )
      }
    },

    confirmButton = {
      Button(
        enabled = validUrl && validNight,

        onClick = {
          val normalizedUrl =
            Prefs.normalizeStatusUrl(urlInput)

          prefs.apiToken = tokenInput.trim()
          prefs.nightModeEnabled = nightEnabled
          prefs.nightModeStart = nightStart
          prefs.nightModeEnd = nightEnd

          onSave(
            normalizedUrl,
            clientIdInput.trim(),
            seoulKeyInput.trim(),
            publicKeyInput.trim()
          )
        }
      ) {
        Text(
          stringResource(
            R.string.settings_save
          )
        )
      }
    },

    dismissButton = {
      TextButton(
        onClick = onDismiss
      ) {
        Text(
          stringResource(
            R.string.settings_close
          )
        )
      }
    }
  )
}
