/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.database.entities

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "private_folders", indices = [Index(value = ["name"], unique = true)])
data class PrivateFolderEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String)
