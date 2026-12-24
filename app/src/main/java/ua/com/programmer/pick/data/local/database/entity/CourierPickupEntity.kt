package ua.com.programmer.pick.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Last known server copy of a pickup registry, so the parcels are visible and
 * a closed registry can be handed over after a restart without a connection.
 */
@Entity(
    tableName = "courier_pickups",
    indices = [Index(value = ["user_id"])]
)
data class CourierPickupEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,

    @ColumnInfo(name = "user_id")
    val userId: String,

    /** OPEN | CLOSED | HANDED_OVER; the last one is kept only to show what was skipped. */
    @ColumnInfo(name = "status")
    val status: String,

    /** The server's pickup object, JSON. */
    @ColumnInfo(name = "payload")
    val payload: String
)
