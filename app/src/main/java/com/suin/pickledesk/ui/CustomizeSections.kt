package com.suin.pickledesk.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.suin.pickledesk.R
import com.suin.pickledesk.data.CustomDDay
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale


// -------------------------------------------------------------
// Public custom D-Day management card
// -------------------------------------------------------------

@Composable
fun CustomDDayManager(
    items: List<CustomDDay>,
    onAdd: (label: String, date: String, sub: String) -> Unit,
    onRemove: (String) -> Unit
) {

    var addDialogVisible by remember {

        mutableStateOf(false)
    }

    DeskCard(
        title = stringResource(
            R.string.custom_dday_title
        ),

        trailing = {

            CustomAddButton(
                onClick = {

                    addDialogVisible = true
                }
            )
        }
    ) {

        if (items.isEmpty()) {

            CustomSectionDescription(
                text = stringResource(
                    R.string.custom_dday_empty
                )
            )

        } else {

            Column(
                modifier =
                    Modifier.fillMaxWidth(),

                verticalArrangement =
                    Arrangement.spacedBy(2.dp)
            ) {

                items.forEachIndexed {
                    index,
                    item ->

                    CustomDDayRow(
                        item = item,

                        onRemove = {

                            onRemove(
                                item.id
                            )
                        }
                    )

                    if (
                        index <
                        items.lastIndex
                    ) {

                        CustomSectionDivider()
                    }
                }
            }
        }
    }


    // ---------------------------------------------------------
    // Add custom D-Day dialog
    // ---------------------------------------------------------

    if (addDialogVisible) {

        CustomDDayAddDialog(
            onDismiss = {

                addDialogVisible = false
            },

            onSave = {
                label,
                date,
                sub ->

                onAdd(
                    label,
                    date,
                    sub
                )

                addDialogVisible = false
            }
        )
    }
}



// -------------------------------------------------------------
// Custom D-Day item row
// -------------------------------------------------------------

@Composable
private fun CustomDDayRow(
    item: CustomDDay,
    onRemove: () -> Unit
) {

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = 2.dp,
                vertical = 8.dp
            ),

        horizontalArrangement =
            Arrangement.spacedBy(8.dp),

        verticalAlignment =
            Alignment.CenterVertically
    ) {

        Column(
            modifier =
                Modifier.weight(1f),

            verticalArrangement =
                Arrangement.spacedBy(5.dp)
        ) {

            Text(
                text = item.label,

                color =
                    DeskColors.TextPrimary,

                fontSize = 15.sp,

                fontWeight =
                    FontWeight.SemiBold,

                lineHeight = 20.sp,

                maxLines = 2,

                overflow =
                    TextOverflow.Ellipsis
            )

            if (item.sub.isNotBlank()) {

                Text(
                    text = item.sub,

                    color =
                        DeskColors.TextSecondary,

                    fontSize = 12.sp,

                    lineHeight = 17.sp,

                    maxLines = 2,

                    overflow =
                        TextOverflow.Ellipsis
                )
            }

            Text(
                text = item.date,

                color =
                    DeskColors.Blue,

                fontSize = 12.sp,

                fontWeight =
                    FontWeight.Medium
            )
        }

        CustomRemoveButton(
            itemTitle =
                item.label,

            onClick =
                onRemove
        )
    }
}



// -------------------------------------------------------------
// Custom D-Day creation dialog
// -------------------------------------------------------------

@Composable
private fun CustomDDayAddDialog(
    onDismiss: () -> Unit,
    onSave: (
        label: String,
        date: String,
        sub: String
    ) -> Unit
) {

    var label by remember {

        mutableStateOf("")
    }

    var date by remember {

        mutableStateOf("")
    }

    var sub by remember {

        mutableStateOf("")
    }

    var errorResourceId by remember {

        mutableStateOf<Int?>(null)
    }

    AlertDialog(
        onDismissRequest =
            onDismiss,

        containerColor =
            DeskColors.Surface,

        title = {

            Text(
                text = stringResource(
                    R.string.custom_dday_dialog_title
                ),

                color =
                    DeskColors.TextPrimary,

                fontSize = 20.sp,

                fontWeight =
                    FontWeight.Bold
            )
        },

        text = {

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(
                        max = 360.dp
                    )
                    .verticalScroll(
                        rememberScrollState()
                    ),

                verticalArrangement =
                    Arrangement.spacedBy(12.dp)
            ) {

                // ---------------------------------------------
                // D-Day label
                // ---------------------------------------------

                OutlinedTextField(
                    value = label,

                    onValueChange = {

                        label = it

                        errorResourceId = null
                    },

                    modifier =
                        Modifier.fillMaxWidth(),

                    label = {

                        Text(
                            stringResource(
                                R.string.custom_field_label
                            )
                        )
                    },

                    singleLine = true,

                    isError =
                        errorResourceId ==
                            R.string.custom_label_required
                )


                // ---------------------------------------------
                // D-Day date
                // ---------------------------------------------

                OutlinedTextField(
                    value = date,

                    onValueChange = {

                        date = it

                        errorResourceId = null
                    },

                    modifier =
                        Modifier.fillMaxWidth(),

                    label = {

                        Text(
                            stringResource(
                                R.string.custom_field_date
                            )
                        )
                    },

                    placeholder = {

                        Text("2026-12-15")
                    },

                    singleLine = true,

                    isError =
                        errorResourceId ==
                            R.string.calendar_invalid_date
                )


                // ---------------------------------------------
                // Optional memo
                // ---------------------------------------------

                OutlinedTextField(
                    value = sub,

                    onValueChange = {

                        sub = it
                    },

                    modifier =
                        Modifier.fillMaxWidth(),

                    label = {

                        Text(
                            stringResource(
                                R.string.custom_field_memo
                            )
                        )
                    },

                    minLines = 2,

                    maxLines = 4
                )


                // ---------------------------------------------
                // Input validation message
                // ---------------------------------------------

                val currentError =
                    errorResourceId

                if (currentError != null) {

                    Text(
                        text = stringResource(
                            currentError
                        ),

                        color =
                            DeskColors.Red,

                        fontSize = 12.sp,

                        lineHeight = 18.sp
                    )
                }
            }
        },

        confirmButton = {

            TextButton(
                onClick = {

                    val normalizedLabel =
                        label.trim()

                    val normalizedDate =
                        date.trim()

                    val normalizedSub =
                        sub.trim()

                    if (
                        normalizedLabel.isBlank()
                    ) {

                        errorResourceId =
                            R.string.custom_label_required

                        return@TextButton
                    }

                    if (
                        !isValidCustomDate(
                            normalizedDate
                        )
                    ) {

                        errorResourceId =
                            R.string.calendar_invalid_date

                        return@TextButton
                    }

                    errorResourceId = null

                    onSave(
                        normalizedLabel,

                        normalizedDate,

                        normalizedSub
                    )
                }
            ) {

                Text(
                    text = stringResource(
                        R.string.calendar_save
                    ),

                    color =
                        DeskColors.Blue,

                    fontWeight =
                        FontWeight.SemiBold
                )
            }
        },

        dismissButton = {

            TextButton(
                onClick = onDismiss
            ) {

                Text(
                    text = stringResource(
                        R.string.calendar_cancel
                    ),

                    color =
                        DeskColors.TextSecondary
                )
            }
        }
    )
}



// -------------------------------------------------------------
// Shared custom item add button
// -------------------------------------------------------------

@Composable
private fun CustomAddButton(
    onClick: () -> Unit
) {

    val accessibilityLabel =
        stringResource(
            R.string.custom_add
        )

    TextButton(
        onClick = onClick,

        modifier = Modifier.semantics {

            contentDescription =
                accessibilityLabel
        }
    ) {

        Text(
            text = "＋",

            color =
                DeskColors.Blue,

            fontSize = 22.sp,

            fontWeight =
                FontWeight.Medium
        )
    }
}


// -------------------------------------------------------------
// Shared custom item remove button
// -------------------------------------------------------------

@Composable
private fun CustomRemoveButton(
    itemTitle: String,
    onClick: () -> Unit
) {

    val accessibilityLabel =
        stringResource(
            R.string.custom_remove_item,

            itemTitle
        )

    TextButton(
        onClick = onClick,

        modifier = Modifier.semantics {

            contentDescription =
                accessibilityLabel
        }
    ) {

        Text(
            text = "✕",

            color =
                DeskColors.Red,

            fontSize = 18.sp,

            fontWeight =
                FontWeight.Medium
        )
    }
}


// -------------------------------------------------------------
// Shared description helper
// -------------------------------------------------------------

@Composable
private fun CustomSectionDescription(
    text: String
) {

    Text(
        text = text,

        modifier = Modifier.padding(
            vertical = 4.dp
        ),

        color =
            DeskColors.TextSecondary,

        fontSize = 12.sp,

        lineHeight = 18.sp
    )
}


// -------------------------------------------------------------
// Local divider helper
// -------------------------------------------------------------

@Composable
private fun CustomSectionDivider() {

    HorizontalDivider(
        modifier =
            Modifier.fillMaxWidth(),

        thickness = 1.dp,

        color =
            DeskColors.Border
    )
}


// -------------------------------------------------------------
// Strict yyyy-MM-dd date validation
// -------------------------------------------------------------

private fun isValidCustomDate(
    value: String
): Boolean {

    val validShape =
        value.matches(
            Regex(
                "[0-9]{4}-[0-9]{2}-[0-9]{2}"
            )
        )

    if (!validShape) {

        return false
    }

    return try {

        val formatter =
            SimpleDateFormat(
                "yyyy-MM-dd",
                Locale.KOREA
            ).apply {

                isLenient = false
            }

        val position =
            ParsePosition(0)

        val parsed =
            formatter.parse(
                value,
                position
            )

        parsed != null &&
            position.index == value.length &&
            position.errorIndex < 0

    } catch (e: Exception) {

        false
    }
}