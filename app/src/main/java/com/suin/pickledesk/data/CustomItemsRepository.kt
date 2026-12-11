package com.suin.pickledesk.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.random.Random


data class CustomDDay(
    val id: String,
    val label: String,
    val date: String,
    val sub: String = ""
)


data class CustomChecklist(
    val id: String,
    val title: String,
    val sub: String = ""
)


class CustomItemsRepository(context: Context) {

    private companion object {

        const val TAG = "CustomItemsRepository"

        const val PREFS_NAME = "pickle_desk_custom"

        const val KEY_DDAYS = "ddays"

        const val KEY_CHECKLIST = "checklist"

        const val JSON_ID = "id"

        const val JSON_LABEL = "label"

        const val JSON_TITLE = "title"

        const val JSON_DATE = "date"

        const val JSON_SUB = "sub"

        const val ID_RANDOM_BOUND = 60_466_176

        const val ID_RANDOM_LENGTH = 5
    }


    private val preferences =
        context.applicationContext.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE
        )

    // Protect read-modify-write operations from overlapping
    // calls made by different threads.
    private val storageLock = Any()


    // ---------------------------------------------------------
    // Observable custom D-Day items
    // ---------------------------------------------------------

    private val _ddays =
        MutableStateFlow(
            loadDDays()
        )

    val ddays: StateFlow<List<CustomDDay>> =
        _ddays.asStateFlow()


    // ---------------------------------------------------------
    // Observable custom checklist items
    // ---------------------------------------------------------

    private val _checklist =
        MutableStateFlow(
            loadChecklist()
        )

    val checklist: StateFlow<List<CustomChecklist>> =
        _checklist.asStateFlow()


    // ---------------------------------------------------------
    // Public D-Day management API
    // ---------------------------------------------------------

    fun addDDay(
        label: String,
        date: String,
        sub: String = ""
    ) {

        val normalizedLabel =
            label.trim()

        val normalizedDate =
            date.trim()

        val normalizedSub =
            sub.trim()

        if (normalizedLabel.isBlank()) {

            Log.w(
                TAG,
                "Cannot add a D-Day with an empty label"
            )

            return
        }

        if (!isValidDate(normalizedDate)) {

            Log.w(
                TAG,
                "Invalid D-Day date format"
            )

            return
        }

        synchronized(storageLock) {

            val item = CustomDDay(
                id = createUniqueId(),

                label = normalizedLabel,

                date = normalizedDate,

                sub = normalizedSub
            )

            val updated =
                _ddays.value + item

            if (saveDDays(updated)) {

                _ddays.value =
                    updated
            }
        }
    }


    fun removeDDay(
        id: String
    ) {

        synchronized(storageLock) {

            val current =
                _ddays.value

            val updated =
                current.filterNot {

                    it.id == id
                }

            if (
                current.size ==
                updated.size
            ) {

                return@synchronized
            }

            if (saveDDays(updated)) {

                _ddays.value =
                    updated
            }
        }
    }


    // ---------------------------------------------------------
    // Public checklist management API
    // ---------------------------------------------------------

    fun addChecklist(
        title: String,
        sub: String = ""
    ) {

        val normalizedTitle =
            title.trim()

        val normalizedSub =
            sub.trim()

        if (normalizedTitle.isBlank()) {

            Log.w(
                TAG,
                "Cannot add a checklist with an empty title"
            )

            return
        }

        synchronized(storageLock) {

            val item = CustomChecklist(
                id = createUniqueId(),

                title = normalizedTitle,

                sub = normalizedSub
            )

            val updated =
                _checklist.value + item

            if (saveChecklist(updated)) {

                _checklist.value =
                    updated
            }
        }
    }


    fun removeChecklist(
        id: String
    ) {

        synchronized(storageLock) {

            val current =
                _checklist.value

            val updated =
                current.filterNot {

                    it.id == id
                }

            if (
                current.size ==
                updated.size
            ) {

                return@synchronized
            }

            if (saveChecklist(updated)) {

                _checklist.value =
                    updated
            }
        }
    }


    // ---------------------------------------------------------
    // D-Day JSON restoration
    // ---------------------------------------------------------

    private fun loadDDays(): List<CustomDDay> {

        return try {

            val stored =
                preferences.getString(
                    KEY_DDAYS,
                    "[]"
                ).orEmpty()

            if (stored.isBlank()) {

                return emptyList()
            }

            val array =
                JSONArray(stored)

            val result =
                mutableListOf<CustomDDay>()

            val knownIds =
                mutableSetOf<String>()

            for (
                index in 0 until array.length()
            ) {

                val item =
                    array.optJSONObject(index)
                        ?: continue

                val id =
                    item.optString(
                        JSON_ID,
                        ""
                    ).trim()

                val label =
                    item.optString(
                        JSON_LABEL,
                        ""
                    ).trim()

                val date =
                    item.optString(
                        JSON_DATE,
                        ""
                    ).trim()

                val sub =
                    item.optString(
                        JSON_SUB,
                        ""
                    )

                if (
                    id.isBlank() ||
                    label.isBlank() ||
                    !isValidDate(date)
                ) {

                    Log.w(
                        TAG,
                        "Skipping invalid D-Day entry: $index"
                    )

                    continue
                }

                if (!knownIds.add(id)) {

                    Log.w(
                        TAG,
                        "Skipping duplicate D-Day ID"
                    )

                    continue
                }

                result.add(
                    CustomDDay(
                        id = id,

                        label = label,

                        date = date,

                        sub = sub
                    )
                )
            }

            result.toList()

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Unable to restore custom D-Day items",
                e
            )

            emptyList()
        }
    }


    // ---------------------------------------------------------
    // Checklist JSON restoration
    // ---------------------------------------------------------

    private fun loadChecklist(): List<CustomChecklist> {

        return try {

            val stored =
                preferences.getString(
                    KEY_CHECKLIST,
                    "[]"
                ).orEmpty()

            if (stored.isBlank()) {

                return emptyList()
            }

            val array =
                JSONArray(stored)

            val result =
                mutableListOf<CustomChecklist>()

            val knownIds =
                mutableSetOf<String>()

            for (
                index in 0 until array.length()
            ) {

                val item =
                    array.optJSONObject(index)
                        ?: continue

                val id =
                    item.optString(
                        JSON_ID,
                        ""
                    ).trim()

                val title =
                    item.optString(
                        JSON_TITLE,
                        ""
                    ).trim()

                val sub =
                    item.optString(
                        JSON_SUB,
                        ""
                    )

                if (
                    id.isBlank() ||
                    title.isBlank()
                ) {

                    Log.w(
                        TAG,
                        "Skipping invalid checklist entry: $index"
                    )

                    continue
                }

                if (!knownIds.add(id)) {

                    Log.w(
                        TAG,
                        "Skipping duplicate checklist ID"
                    )

                    continue
                }

                result.add(
                    CustomChecklist(
                        id = id,

                        title = title,

                        sub = sub
                    )
                )
            }

            result.toList()

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Unable to restore custom checklist items",
                e
            )

            emptyList()
        }
    }


    // ---------------------------------------------------------
    // D-Day JSON persistence
    // ---------------------------------------------------------

    private fun saveDDays(
        items: List<CustomDDay>
    ): Boolean {

        return try {

            val array =
                JSONArray()

            items.forEach { item ->

                val json =
                    JSONObject().apply {

                        put(
                            JSON_ID,
                            item.id
                        )

                        put(
                            JSON_LABEL,
                            item.label
                        )

                        put(
                            JSON_DATE,
                            item.date
                        )

                        put(
                            JSON_SUB,
                            item.sub
                        )
                    }

                array.put(json)
            }

            preferences.edit()
                .putString(
                    KEY_DDAYS,
                    array.toString()
                )
                .apply()

            true

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Unable to save custom D-Day items",
                e
            )

            false
        }
    }


    // ---------------------------------------------------------
    // Checklist JSON persistence
    // ---------------------------------------------------------

    private fun saveChecklist(
        items: List<CustomChecklist>
    ): Boolean {

        return try {

            val array =
                JSONArray()

            items.forEach { item ->

                val json =
                    JSONObject().apply {

                        put(
                            JSON_ID,
                            item.id
                        )

                        put(
                            JSON_TITLE,
                            item.title
                        )

                        put(
                            JSON_SUB,
                            item.sub
                        )
                    }

                array.put(json)
            }

            preferences.edit()
                .putString(
                    KEY_CHECKLIST,
                    array.toString()
                )
                .apply()

            true

        } catch (e: Exception) {

            Log.w(
                TAG,
                "Unable to save custom checklist items",
                e
            )

            false
        }
    }


    // ---------------------------------------------------------
    // Unique custom item ID generation
    //
    // Timestamp base36 + random base36 suffix.
    // ---------------------------------------------------------

    private fun createUniqueId(): String {

        while (true) {

            val timestamp =
                System.currentTimeMillis()
                    .toString(36)

            val randomSuffix =
                Random.nextInt(
                    ID_RANDOM_BOUND
                ).toString(36)
                    .padStart(
                        ID_RANDOM_LENGTH,
                        '0'
                    )

            val candidate =
                timestamp + randomSuffix

            val existsInDDays =
                _ddays.value.any {

                    it.id == candidate
                }

            val existsInChecklist =
                _checklist.value.any {

                    it.id == candidate
                }

            if (
                !existsInDDays &&
                !existsInChecklist
            ) {

                return candidate
            }
        }
    }


    // ---------------------------------------------------------
    // Strict yyyy-MM-dd validation
    //
    // SimpleDateFormat is compatible with minSdk 24.
    // ---------------------------------------------------------

    private fun isValidDate(
        value: String
    ): Boolean {

        if (
            !value.matches(
                Regex(
                    "[0-9]{4}-[0-9]{2}-[0-9]{2}"
                )
            )
        ) {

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
}