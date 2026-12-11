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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.data.ScheduleItem
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * 서버 저장 진행 상태를 한 줄로 보여준다.
 */
@Composable
fun SaveStatusBar(
  saving: Boolean,
  message: String?
) {

  val displayText = if (saving) {
    "저장 중…"
  } else {
    message.orEmpty()
  }

  if (displayText.isBlank()) {
    return
  }

  Text(
    text = displayText,

    modifier = Modifier.fillMaxWidth(),

    color = DeskColors.TextSecondary,

    fontSize = 12.sp,

    lineHeight = 18.sp,

    maxLines = 1,

    overflow = TextOverflow.Ellipsis
  )
}

/**
 * 서버 일정 추가 및 수정 다이얼로그.
 */
@Composable
fun ScheduleItemDialog(
  initial: ScheduleItem?,
  onDismiss: () -> Unit,
  onSave: (ScheduleItem) -> Unit,
  onDelete: (() -> Unit)? = null
) {

  val initialTime = remember(initial) {

    ScheduleTimePattern.find(
      initial?.let {
        "${it.title} ${it.sub}"
      }.orEmpty()
    )?.value.orEmpty()
  }

  var date by remember(initial) {
    mutableStateOf(
      initial?.date.orEmpty()
    )
  }

  var time by remember(initial) {
    mutableStateOf(initialTime)
  }

  var title by remember(initial) {
    mutableStateOf(
      initial?.title.orEmpty()
    )
  }

  var sub by remember(initial) {
    mutableStateOf(
      initial?.sub.orEmpty()
    )
  }

  var dateError by remember(initial) {
    mutableStateOf<String?>(null)
  }

  var timeError by remember(initial) {
    mutableStateOf<String?>(null)
  }

  var titleError by remember(initial) {
    mutableStateOf<String?>(null)
  }

  var deleteConfirmationVisible by
  remember(initial) {

    mutableStateOf(false)
  }

  fun submit() {

    val normalizedDate =
      normalizeScheduleDate(date)

    val cleanTime = time.trim()
    val cleanTitle = title.trim()
    val cleanSub = sub.trim()

    dateError = if (normalizedDate == null) {

      "올바른 날짜를 입력해 주세요"

    } else {

      null
    }

    timeError = if (
      cleanTime.isNotEmpty() &&
      !ScheduleTimePattern.matches(cleanTime)
    ) {

      "HH:mm 형식으로 입력해 주세요"

    } else {

      null
    }

    titleError = if (cleanTitle.isBlank()) {

      "제목을 입력해 주세요"

    } else {

      null
    }

    if (
      normalizedDate == null ||
      dateError != null ||
      timeError != null ||
      titleError != null
    ) {
      return
    }

    val combinedText = "$cleanTitle $cleanSub"

    val containsEnteredTime =
      ScheduleTimePattern
        .findAll(combinedText)
        .any {
          it.value == cleanTime
        }

    val finalTitle = if (
      cleanTime.isNotBlank() &&
      cleanTime != initialTime &&
      !containsEnteredTime
    ) {

      "$cleanTitle ($cleanTime)"

    } else {

      cleanTitle
    }

    val result = ScheduleItem(
      date = normalizedDate,
      title = finalTitle,
      sub = cleanSub,
      transit = initial?.transit
    )

    onSave(result)
    onDismiss()
  }

  AlertDialog(
    onDismissRequest = onDismiss,

    containerColor = DeskColors.Surface,

    title = {

      Text(
        text = if (initial == null) {

          "일정 추가"

        } else {

          "일정 수정"
        },

        color = DeskColors.TextPrimary
      )
    },

    text = {

      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(
            rememberScrollState()
          ),

        verticalArrangement =
          Arrangement.spacedBy(12.dp)
      ) {

        OutlinedTextField(
          value = date,

          onValueChange = {
            date = it
            dateError = null
          },

          modifier = Modifier.fillMaxWidth(),

          label = {
            Text("날짜")
          },

          placeholder = {
            Text("12/14 월")
          },

          singleLine = true,

          isError = dateError != null,

          supportingText = {

            dateError?.let {
              Text(it)
            }
          },

          keyboardOptions = KeyboardOptions(
            imeAction = ImeAction.Next
          )
        )

        OutlinedTextField(
          value = time,

          onValueChange = {
            time = it
            timeError = null
          },

          modifier = Modifier.fillMaxWidth(),

          label = {
            Text("시간 (선택)")
          },

          placeholder = {
            Text("HH:mm")
          },

          singleLine = true,

          isError = timeError != null,

          supportingText = {

            timeError?.let {
              Text(it)
            }
          },

          keyboardOptions = KeyboardOptions(
            imeAction = ImeAction.Next
          )
        )

        OutlinedTextField(
          value = title,

          onValueChange = {
            title = it
            titleError = null
          },

          modifier = Modifier.fillMaxWidth(),

          label = {
            Text("제목")
          },

          singleLine = true,

          isError = titleError != null,

          supportingText = {

            titleError?.let {
              Text(it)
            }
          },

          keyboardOptions = KeyboardOptions(
            imeAction = ImeAction.Next
          )
        )

        OutlinedTextField(
          value = sub,

          onValueChange = {
            sub = it
          },

          modifier = Modifier.fillMaxWidth(),

          label = {
            Text("부제 / 메모")
          },

          minLines = 2,

          maxLines = 4
        )
      }
    },

    confirmButton = {

      Button(
        onClick = {
          submit()
        }
      ) {

        Text("저장")
      }
    },

    dismissButton = {

      Row(
        verticalAlignment =
          Alignment.CenterVertically
      ) {

        if (initial != null && onDelete != null) {

          TextButton(
            onClick = {

              deleteConfirmationVisible = true
            }
          ) {

            Text(
              text = "삭제",
              color = DeskColors.Red
            )
          }
        }

        TextButton(
          onClick = onDismiss
        ) {

          Text("취소")
        }
      }
    }
  )

  if (deleteConfirmationVisible && initial != null && onDelete != null) {

    AlertDialog(
      onDismissRequest = {
        deleteConfirmationVisible = false
      },

      containerColor = DeskColors.Surface,

      title = {
        Text("일정 삭제")
      },

      text = {
        Text("이 일정을 삭제할까요?")
      },

      confirmButton = {

        TextButton(
          onClick = {

            deleteConfirmationVisible = false
            onDelete()
            onDismiss()
          }
        ) {

          Text(
            text = "삭제",
            color = DeskColors.Red
          )
        }
      },

      dismissButton = {

        TextButton(
          onClick = {

            deleteConfirmationVisible = false
          }
        ) {

          Text("취소")
        }
      }
    )
  }
}

private val ScheduleTimePattern = Regex(
  """(?<!\d)(?:[01]\d|2[0-3]):[0-5]\d(?!\d)"""
)

private val ScheduleIsoDatePattern = Regex(
  """^(\d{4})-(\d{1,2})-(\d{1,2})$"""
)

private val ScheduleSeparatedDatePattern = Regex(
  """^(\d{1,2})[/-](\d{1,2})(?:\s*(?:\([월화수목금토일]\)|[월화수목금토일]))?$"""
)

private val ScheduleCompactDatePattern = Regex(
  """^(\d{1,2})(\d{1,2})$"""
)

/**
 * 12/14, 12/14 월, 12-14, 1214, 2026-12-14 입력을
 * "12/14 (월)" 형식으로 정규화한다.
 */
internal fun normalizeScheduleDate(
  raw: String
): String? {

  val input = raw.trim()

  if (input.isEmpty()) {
    return null
  }

  val currentYear =
    Calendar.getInstance().get(Calendar.YEAR)

  val isoMatch =
    ScheduleIsoDatePattern.matchEntire(input)

  val separatedMatch =
    ScheduleSeparatedDatePattern.matchEntire(input)

  val compactMatch =
    ScheduleCompactDatePattern.matchEntire(input)

  val year: Int
  val month: Int
  val day: Int

  when {

    isoMatch != null -> {

      year = isoMatch.groupValues[1]
        .toIntOrNull() ?: return null
      month = isoMatch.groupValues[2]
        .toIntOrNull() ?: return null
      day = isoMatch.groupValues[3]
        .toIntOrNull() ?: return null
    }

    separatedMatch != null -> {

      year = currentYear
      month = separatedMatch.groupValues[1]
        .toIntOrNull() ?: return null
      day = separatedMatch.groupValues[2]
        .toIntOrNull() ?: return null
    }

    compactMatch != null -> {

      year = currentYear
      month = compactMatch.groupValues[1]
        .toIntOrNull() ?: return null
      day = compactMatch.groupValues[2]
        .toIntOrNull() ?: return null
    }

    else -> return null
  }

  if (
    year !in 1..9999 ||
    month !in 1..12 ||
    day !in 1..31
  ) {
    return null
  }

  return try {

    val calendar = Calendar.getInstance().apply {

      clear()
      isLenient = false
      set(year, month - 1, day, 12, 0, 0)
    }

    val parsedDate = calendar.time

    SimpleDateFormat(
      "M/d (E)",
      Locale.KOREA
    ).format(parsedDate)

  } catch (_: IllegalArgumentException) {

    null
  }
}
