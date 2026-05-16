package com.smartvideo.summarization.data.repository

import com.smartvideo.summarization.database.dao.PersonDao
import com.smartvideo.summarization.database.entity.PersonEntity
import com.smartvideo.summarization.domain.model.Person
import com.smartvideo.summarization.utils.AppConstants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PersonRepository @Inject constructor(
    private val dao: PersonDao
) {
    private val _people = MutableStateFlow<List<Person>>(emptyList())
    val people: StateFlow<List<Person>> = _people.asStateFlow()

    init { refresh() }

    fun refresh() {
        _people.value = dao.getAll().map { it.toDomain() }
    }

    /** Register a brand-new person with one or more L2-normalised embeddings. */
    suspend fun register(name: String, embeddings: List<FloatArray>): Long =
        withContext(Dispatchers.IO) {
            val entity = PersonEntity.build(name, embeddings, AppConstants.FACE_EMBEDDING_DIM)
            val id = dao.insert(entity)
            refresh()
            id
        }

    /** Append one embedding to an existing person (no duplicates created). */
    suspend fun appendEmbedding(personId: Long, embedding: FloatArray): Boolean =
        withContext(Dispatchers.IO) {
            val existing = dao.getById(personId) ?: return@withContext false
            val dim = AppConstants.FACE_EMBEDDING_DIM
            require(embedding.size == dim) { "Embedding must be $dim-D" }
            val newCount = existing.embeddingCount + 1
            val flat = FloatArray(newCount * dim)
            System.arraycopy(existing.embeddings, 0, flat, 0, existing.embeddings.size)
            System.arraycopy(embedding, 0, flat, existing.embeddings.size, dim)
            existing.embeddings = flat
            existing.embeddingCount = newCount
            dao.insert(existing)              // ObjectBox put() = upsert
            refresh()
            true
        }

    suspend fun delete(id: Long): Boolean = withContext(Dispatchers.IO) {
        val ok = dao.deleteById(id)
        refresh()
        ok
    }

    suspend fun all(): List<PersonEntity> = withContext(Dispatchers.IO) { dao.getAll() }

    private fun PersonEntity.toDomain() = Person(
        id = id,
        name = name,
        embeddingCount = embeddingCount,
        createdAt = createdAt
    )
}
