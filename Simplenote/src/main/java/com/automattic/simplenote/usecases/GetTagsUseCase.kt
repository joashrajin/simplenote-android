package com.automattic.simplenote.usecases

import com.automattic.simplenote.models.Note
import com.automattic.simplenote.models.Tag
import com.automattic.simplenote.models.TagItem
import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.repositories.TagsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/**
 * Since the collaborators are saved as tags, those need to be filtered before returning the tags.
 */
class GetTagsUseCase @Inject constructor(
    private val tagsRepository: TagsRepository,
    private val collaboratorsRepository: CollaboratorsRepository
) {

    suspend fun allTags(sortAlphabetically: Boolean = false): List<TagItem> {
        return tagsRepository.allTags(sortAlphabetically)
            .filter { tagItem -> !collaboratorsRepository.isValidCollaborator(tagItem.tag.name) }
    }

    suspend fun searchTags(query: String, sortAlphabetically: Boolean = false): List<TagItem> {
        return tagsRepository.searchTags(query, sortAlphabetically)
            .filter { tagItem -> !collaboratorsRepository.isValidCollaborator(tagItem.tag.name) }
    }

    fun navigationTags(sortAlphabetically: Boolean): Flow<List<Tag>> {
        return tagsRepository.navigationTags(sortAlphabetically).map { tags ->
            tags.filter { tag -> !collaboratorsRepository.isValidCollaborator(tag.name) }
        }
    }

    fun renamedTo(key: String): String? = tagsRepository.renamedTo(key)

    fun getTags(note: Note): List<String> {
        return note.tags.filter { tag -> !collaboratorsRepository.isValidCollaborator(tag) }
    }
}
