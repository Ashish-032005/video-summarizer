package com.smartvideo.summarization.database.entity

import io.objectbox.annotation.Entity
import io.objectbox.annotation.Id

/**
 * Registered person in the face database.
 *
 * Each person can have MULTIPLE 512-D embeddings (5–6 recommended) — different
 * angles / lighting / expressions. At match time we take the *max* cosine
 * similarity across all of a person's embeddings, which is far more robust
 * than relying on a single shot.
 *
 * Storage layout: all embeddings are concatenated into one [embeddings]
 * float array of length (N * 512). [embeddingCount] tells us N.
 */
@Entity
data class PersonEntity(
    @Id var id: Long = 0,
    var name: String = "",
    /** Concatenated L2-normalised 512-D vectors. Length = embeddingCount * 512. */
    var embeddings: FloatArray = FloatArray(0),
    var embeddingCount: Int = 0,
    var createdAt: Long = System.currentTimeMillis()
) {
    /** Returns the i-th embedding as a 512-D slice. */
    fun embeddingAt(index: Int, dim: Int = 512): FloatArray {
        require(index in 0 until embeddingCount) { "Embedding index out of range" }
        val out = FloatArray(dim)
        System.arraycopy(embeddings, index * dim, out, 0, dim)
        return out
    }

    /** Iterate all embeddings as a sequence of float arrays. */
    fun forEachEmbedding(dim: Int = 512, block: (FloatArray) -> Unit) {
        for (i in 0 until embeddingCount) block(embeddingAt(i, dim))
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PersonEntity) return false
        return id == other.id
    }
    override fun hashCode(): Int = id.hashCode()

    companion object {
        /** Build a person from a list of L2-normalised embeddings. */
        fun build(name: String, embeddings: List<FloatArray>, dim: Int = 512): PersonEntity {
            require(embeddings.isNotEmpty()) { "At least one embedding required" }
            require(embeddings.all { it.size == dim }) { "All embeddings must be $dim-D" }
            val flat = FloatArray(embeddings.size * dim)
            embeddings.forEachIndexed { i, e ->
                System.arraycopy(e, 0, flat, i * dim, dim)
            }
            return PersonEntity(
                name = name.trim(),
                embeddings = flat,
                embeddingCount = embeddings.size
            )
        }
    }
}
