package io.nisfeb.talon.data

import androidx.room.Entity
import androidx.compose.runtime.Immutable
import androidx.room.PrimaryKey

/**
 * Sparse rail-visibility override. Contains rows only for items whose
 * visibility differs from [io.nisfeb.talon.ui.RailItem.defaultVisible]
 * (explicit `visible = false` for default-on items, explicit `visible = true`
 * for default-off items). Absence of a row means `defaultVisible`.
 * [io.nisfeb.talon.urbit.SettingsSyncImpl] keeps the v2 wire bucket
 * (`rail-items-v2`) sparse the same way.
 */
@Immutable
@Entity(tableName = "rail_item_prefs")
data class RailItemPrefEntity(
    @PrimaryKey val itemName: String,   // RailItem.name
    val visible: Boolean,
)
