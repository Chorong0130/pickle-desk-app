package com.suin.pickledesk.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.suin.pickledesk.BuildConfig
import com.suin.pickledesk.R
import com.suin.pickledesk.data.UpdateState

/**
 * 업데이트 알림 카드.
 *
 * @param showStatus false 면 홈 화면처럼 "업데이트 있음/진행 중"일 때만 보인다.
 *                   true 면 설정 화면처럼 확인 결과(최신·실패 포함)를 모두 보여 준다.
 */
@Composable
fun UpdateBanner(
    state: UpdateState,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    showStatus: Boolean = false
) {

    when (state) {
        is UpdateState.Idle -> {
            if (!showStatus) return
        }

        UpdateState.Checking -> {
            if (!showStatus) return
        }

        is UpdateState.Error -> {
            if (!showStatus && state.retry == null) {
                return
            }
        }

        else -> Unit
    }

    val actionable = when (state) {
        is UpdateState.Available -> true
        is UpdateState.ReadyToInstall -> true
        is UpdateState.Error -> state.retry != null
        else -> false
    }

    val isError = state is UpdateState.Error

    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }

    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    val actionText = when (state) {
        is UpdateState.Available ->
            stringResource(R.string.update_action)

        is UpdateState.ReadyToInstall ->
            stringResource(R.string.update_install)

        is UpdateState.Error -> {
            if (state.retry != null) {
                stringResource(R.string.update_retry)
            } else {
                null
            }
        }

        else -> null
    }

    val title = when (state) {
        is UpdateState.Idle -> {
            stringResource(
                if (state.checked) {
                    R.string.update_latest
                } else {
                    R.string.update_not_checked
                }
            )
        }

        UpdateState.Checking ->
            stringResource(R.string.update_checking)

        is UpdateState.Available -> stringResource(
            R.string.update_available,
            state.version
        )

        is UpdateState.Downloading ->
            stringResource(R.string.update_downloading)

        is UpdateState.ReadyToInstall -> stringResource(
            R.string.update_ready,
            state.release.version
        )

        is UpdateState.Error ->
            stringResource(state.messageRes)
    }

    val description = when (state) {
        is UpdateState.Available -> stringResource(
            R.string.update_current_version,
            BuildConfig.VERSION_NAME
        )

        is UpdateState.ReadyToInstall -> {
            stringResource(
                if (state.permissionRequired) {
                    R.string.update_permission_required
                } else {
                    R.string.update_ready_description
                }
            )
        }

        else -> null
    }

    val cardModifier = modifier
        .fillMaxWidth()
        .then(
            if (actionable) {
                Modifier.clickable(onClick = onAction)
            } else {
                Modifier
            }
        )

    Card(
        modifier = cardModifier,
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor
        )
    ) {

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement =
                    Arrangement.spacedBy(12.dp)
            ) {

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement =
                        Arrangement.spacedBy(4.dp)
                ) {

                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (description != null) {
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (actionText != null) {
                    Text(
                        text = actionText,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (
                    state is UpdateState.Downloading &&
                    state.percent >= 0
                ) {
                    Text(
                        text = stringResource(
                            R.string.update_percent,
                            state.percent
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            when (state) {
                UpdateState.Checking -> {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = contentColor
                    )
                }

                is UpdateState.Downloading -> {
                    if (state.percent >= 0) {
                        LinearProgressIndicator(
                            progress = {
                                state.percent
                                    .coerceIn(0, 100) / 100f
                            },
                            modifier = Modifier.fillMaxWidth(),
                            color = contentColor
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = contentColor
                        )
                    }
                }

                else -> Unit
            }
        }
    }
}
