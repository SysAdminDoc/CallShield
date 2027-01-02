package com.sysadmindoc.callshield.domain.usecase

import com.sysadmindoc.callshield.data.KeywordPreset
import com.sysadmindoc.callshield.data.TimeSchedule
import com.sysadmindoc.callshield.data.model.HashWildcardRule
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.model.WildcardRule
import com.sysadmindoc.callshield.domain.repository.BlocklistRepository
import javax.inject.Inject

@Suppress("TooManyFunctions")
class ManageBlocklistUseCase
    @Inject
    constructor(
        private val repository: BlocklistRepository,
    ) {
        suspend fun blockNumber(
            number: String,
            type: String = "unknown",
            description: String = "",
        ) = repository.blockNumber(number, type, description)

        suspend fun temporaryBlockNumber(
            number: String,
            expiresAt: Long,
            type: String = "unknown",
            description: String = "",
        ) = repository.temporaryBlockNumber(number, expiresAt, type, description)

        suspend fun temporaryAllowNumber(
            number: String,
            expiresAt: Long,
            description: String = "",
        ) = repository.temporaryAllowNumber(number, expiresAt, description)

        suspend fun unblockNumber(number: SpamNumber) = repository.unblockNumber(number)

        suspend fun addWildcardRule(
            pattern: String,
            isRegex: Boolean = false,
            description: String = "",
            schedule: TimeSchedule = TimeSchedule(),
            expiresAt: Long? = null,
        ) = repository.addWildcardRule(pattern, isRegex, description, schedule, expiresAt)

        suspend fun deleteWildcardRule(rule: WildcardRule) = repository.deleteWildcardRule(rule)

        suspend fun toggleWildcardRule(
            id: Long,
            enabled: Boolean,
        ) = repository.toggleWildcardRule(id, enabled)

        suspend fun addHashWildcardRule(
            pattern: String,
            description: String = "",
            schedule: TimeSchedule = TimeSchedule(),
            expiresAt: Long? = null,
        ): Boolean = repository.addHashWildcardRule(pattern, description, schedule, expiresAt)

        suspend fun deleteHashWildcardRule(rule: HashWildcardRule) = repository.deleteHashWildcardRule(rule)

        suspend fun toggleHashWildcardRule(
            id: Long,
            enabled: Boolean,
        ) = repository.toggleHashWildcardRule(id, enabled)

        suspend fun addKeywordRule(
            keyword: String,
            caseSensitive: Boolean = false,
            description: String = "",
            schedule: TimeSchedule = TimeSchedule(),
            ignoreAccents: Boolean = false,
        ) = repository.addKeywordRule(keyword, caseSensitive, description, schedule, ignoreAccents)

        suspend fun addKeywordPreset(preset: KeywordPreset) = repository.addKeywordPreset(preset)

        suspend fun deleteKeywordRule(rule: SmsKeywordRule) = repository.deleteKeywordRule(rule)

        suspend fun toggleKeywordRule(
            id: Long,
            enabled: Boolean,
        ) = repository.toggleKeywordRule(id, enabled)

        suspend fun addToWhitelist(
            number: String,
            description: String = "",
            isEmergency: Boolean = false,
            rangeDigits: Int? = null,
            name: String? = null,
        ) = repository.addToWhitelist(number, description, isEmergency, rangeDigits, name)

        suspend fun removeFromWhitelist(entry: WhitelistEntry) = repository.removeFromWhitelist(entry)

        suspend fun setWhitelistEmergency(
            id: Long,
            emergency: Boolean,
        ) = repository.setWhitelistEmergency(id, emergency)

        suspend fun setWhitelistRange(
            id: Long,
            rangeDigits: Int,
        ) = repository.setWhitelistRange(id, rangeDigits)
    }
