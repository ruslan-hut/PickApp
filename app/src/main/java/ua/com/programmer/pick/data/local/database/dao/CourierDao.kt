package ua.com.programmer.pick.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import ua.com.programmer.pick.data.local.database.entity.CourierOperationEntity
import ua.com.programmer.pick.data.local.database.entity.CourierPickupEntity

@Dao
interface CourierDao {

    // --- Operation queue ---

    @Insert
    suspend fun insertOperation(operation: CourierOperationEntity): Long

    @Insert
    suspend fun insertOperations(operations: List<CourierOperationEntity>)

    @Query("SELECT * FROM courier_operations WHERE user_id = :userId ORDER BY seq ASC")
    fun observeOperations(userId: String): Flow<List<CourierOperationEntity>>

    @Query("SELECT * FROM courier_operations WHERE user_id = :userId AND status = 'PENDING' ORDER BY seq ASC")
    suspend fun getPending(userId: String): List<CourierOperationEntity>

    /** Unsent work of every courier: survives the wipe on logout. */
    @Query("SELECT * FROM courier_operations WHERE status = 'PENDING' ORDER BY seq ASC")
    suspend fun getAllPending(): List<CourierOperationEntity>

    @Query("UPDATE courier_operations SET status = 'REJECTED', error_message = :message WHERE seq = :seq")
    suspend fun markRejected(seq: Long, message: String)

    @Query("DELETE FROM courier_operations WHERE seq = :seq")
    suspend fun deleteOperation(seq: Long)

    /** Earlier refusals of the same code / registry, once it has a newer answer. */
    @Query(
        "DELETE FROM courier_operations WHERE user_id = :userId AND type = :type AND target = :target " +
            "AND status = 'REJECTED' AND seq < :beforeSeq"
    )
    suspend fun deleteOlderRejected(userId: String, type: String, target: String, beforeSeq: Long)

    // --- Pickup cache ---

    @Query("SELECT * FROM courier_pickups WHERE user_id = :userId")
    fun observePickups(userId: String): Flow<List<CourierPickupEntity>>

    @Query("SELECT * FROM courier_pickups WHERE user_id = :userId")
    suspend fun getPickups(userId: String): List<CourierPickupEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPickups(pickups: List<CourierPickupEntity>)

    @Query("DELETE FROM courier_pickups WHERE id = :id")
    suspend fun deletePickup(id: String)

    /** Drops the active registries the server no longer lists. */
    @Query("DELETE FROM courier_pickups WHERE user_id = :userId AND status IN ('OPEN', 'CLOSED') AND id NOT IN (:keepIds)")
    suspend fun deleteActivePickupsNotIn(userId: String, keepIds: List<String>)
}
