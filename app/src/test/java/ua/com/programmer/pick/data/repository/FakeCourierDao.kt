package ua.com.programmer.pick.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import ua.com.programmer.pick.data.local.database.dao.CourierDao
import ua.com.programmer.pick.data.local.database.entity.CourierOperationEntity
import ua.com.programmer.pick.data.local.database.entity.CourierPickupEntity

/** The two tables in memory: outlives a repository instance, like the database outlives the process. */
class FakeCourierDao : CourierDao {

    val operations = MutableStateFlow<List<CourierOperationEntity>>(emptyList())
    val pickups = MutableStateFlow<List<CourierPickupEntity>>(emptyList())
    private var nextSeq = 1L

    override suspend fun insertOperation(operation: CourierOperationEntity): Long {
        val seq = nextSeq++
        operations.value += operation.copy(seq = seq)
        return seq
    }

    override suspend fun insertOperations(operations: List<CourierOperationEntity>) {
        this.operations.value += operations
    }

    override fun observeOperations(userId: String): Flow<List<CourierOperationEntity>> =
        operations.map { rows -> rows.filter { it.userId == userId }.sortedBy { it.seq } }

    override suspend fun getPending(userId: String): List<CourierOperationEntity> =
        getAllPending().filter { it.userId == userId }

    override suspend fun getAllPending(): List<CourierOperationEntity> =
        operations.value.filter { it.status == CourierOperationEntity.STATUS_PENDING }.sortedBy { it.seq }

    override suspend fun markRejected(seq: Long, message: String) {
        operations.value = operations.value.map {
            if (it.seq == seq) it.copy(status = CourierOperationEntity.STATUS_REJECTED, errorMessage = message) else it
        }
    }

    override suspend fun deleteOperation(seq: Long) {
        operations.value = operations.value.filter { it.seq != seq }
    }

    override suspend fun deleteOlderRejected(userId: String, type: String, target: String, beforeSeq: Long) {
        operations.value = operations.value.filterNot {
            it.userId == userId && it.type == type && it.target == target &&
                it.status == CourierOperationEntity.STATUS_REJECTED && it.seq < beforeSeq
        }
    }

    override fun observePickups(userId: String): Flow<List<CourierPickupEntity>> =
        pickups.map { rows -> rows.filter { it.userId == userId } }

    override suspend fun getPickups(userId: String): List<CourierPickupEntity> =
        pickups.value.filter { it.userId == userId }

    override suspend fun upsertPickups(pickups: List<CourierPickupEntity>) {
        val ids = pickups.map { it.id }
        this.pickups.value = this.pickups.value.filter { it.id !in ids } + pickups
    }

    override suspend fun deletePickup(id: String) {
        pickups.value = pickups.value.filter { it.id != id }
    }

    override suspend fun deleteActivePickupsNotIn(userId: String, keepIds: List<String>) {
        pickups.value = pickups.value.filterNot {
            it.userId == userId && it.status in listOf("OPEN", "CLOSED") && it.id !in keepIds
        }
    }
}
