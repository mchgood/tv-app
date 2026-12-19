package com.hometv.app.model

import kotlinx.serialization.json.*

private val adult = listOf("成人", "色情", "情色", "18+", "adult", "porn")

fun FamilyRules.allowsText(text: String) = (adult + blockedKeywords).none {
    it.isNotBlank() && text.contains(it.trim(), ignoreCase = true)
}

fun FamilyRules.allowsVod(text: String, categories: String): Boolean {
    if (categories.isBlank() && blockedCategories.isNotEmpty()) return false
    return allowsText(text) && allowsText(categories) && blockedCategories.none {
        it.isNotBlank() && categories.contains(it.trim(), ignoreCase = true)
    }
}

fun JsonObject.familyCategories() = listOf("type_name", "vod_class", "category", "categories", "genre", "genres", "class")
    .flatMap { key -> when (val field = this[key]) {
        is JsonArray -> field.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> listOfNotNull(field.contentOrNull)
        else -> emptyList()
    } }.joinToString(" ").trim()

fun RemoteConfig.restricted(rules: FamilyRules): RemoteConfig {
    val visible = channels.filter { it.id !in rules.blockedChannels && adult.none { word -> it.name.contains(word, true) } }
    return copy(family = rules, channels = visible,
        defaultChannelId = visible.firstOrNull { it.id == defaultChannelId }?.id ?: visible.firstOrNull()?.id.orEmpty())
}
