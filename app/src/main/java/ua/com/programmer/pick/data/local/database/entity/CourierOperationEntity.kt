package ua.com.programmer.pick.data.local.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * A courier's scan or hand-over the server has not accepted yet. The row lives
 * until the server answers: accepted → deleted, refused → [STATUS_REJECTED]
 * with the server's text. There is no attempt counter on purpose — a network
 * failure changes nothing here.
 */
@Entity(
    tableName = "courier_operations",
    indices = [Index(value = ["user_id"])]
)
data class CourierOperationEntity(
    /** Replay order. */
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "seq")
    val seq: Long = 0,

    /** The courier who did it: never sent under another worker's session. */
    @ColumnInfo(name = "user_id")
    val userId: String,

    /** `CourierOperationType` name. */
    @ColumnInfo(name = "type")
    val type: String,

    /** SCAN: the scanned code as is; HANDOVER: the pickup id. */
    @ColumnInfo(name = "target")
    val target: String,

    @ColumnInfo(name = "client_ts")
    val clientTs: Long,

    @ColumnInfo(name = "status")
    val status: String = STATUS_PENDING,

    @ColumnInfo(name = "error_message")
    val errorMessage: String? = null
) {
    companion object {
        const val STATUS_PENDING = "PENDING"
        const val STATUS_REJECTED = "REJECTED"
    }
}
