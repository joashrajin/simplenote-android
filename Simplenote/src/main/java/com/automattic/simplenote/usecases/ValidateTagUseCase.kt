package com.automattic.simplenote.usecases

import com.automattic.simplenote.repositories.CollaboratorsRepository
import com.automattic.simplenote.repositories.TagsRepository
import javax.inject.Inject

class ValidateTagUseCase @Inject constructor(
    private val tagsRepository: TagsRepository,
    private val collaboratorsRepository: CollaboratorsRepository) {

    fun validateTagFormat(tagName: String): TagValidationResult = when {
        tagName.isEmpty() -> TagValidationResult.TagEmpty
        tagName.any { it.isWhitespace() } -> TagValidationResult.TagWithSpaces
        collaboratorsRepository.isValidCollaborator(tagName) -> TagValidationResult.TagIsCollaborator
        !tagsRepository.isTagValid(tagName) -> TagValidationResult.TagTooLong
        else -> TagValidationResult.TagValid
    }

    suspend fun isTagValid(tagName: String): TagValidationResult {
        val formatResult = validateTagFormat(tagName)
        if (formatResult != TagValidationResult.TagValid) {
            return formatResult
        }
        return if (!tagsRepository.isTagMissing(tagName)) {
            TagValidationResult.TagExists
        } else {
            TagValidationResult.TagValid
        }
    }

    sealed class TagValidationResult {
        object TagValid : TagValidationResult()
        object TagEmpty : TagValidationResult()
        object TagWithSpaces : TagValidationResult()
        object TagTooLong : TagValidationResult()
        object TagIsCollaborator : TagValidationResult()
        object TagExists : TagValidationResult()
    }
}
