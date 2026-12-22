package com.example.jchat.data.update

private val VERSION_PATTERN =
    Regex("^[vV]?(\\d+(?:\\.\\d+)*)(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$")

fun compareReleaseVersions(first: String, second: String): Int {
    val firstVersion = parseVersion(first)
    val secondVersion = parseVersion(second)
    val componentCount = maxOf(firstVersion.numbers.size, secondVersion.numbers.size)
    for (index in 0 until componentCount) {
        val comparison = firstVersion.numbers.getOrElse(index) { 0 }
            .compareTo(secondVersion.numbers.getOrElse(index) { 0 })
        if (comparison != 0) return comparison
    }

    if (firstVersion.preRelease == null && secondVersion.preRelease == null) return 0
    if (firstVersion.preRelease == null) return 1
    if (secondVersion.preRelease == null) return -1

    val firstIdentifiers = firstVersion.preRelease.split('.')
    val secondIdentifiers = secondVersion.preRelease.split('.')
    for (index in 0 until minOf(firstIdentifiers.size, secondIdentifiers.size)) {
        val left = firstIdentifiers[index]
        val right = secondIdentifiers[index]
        val leftNumber = left.toLongOrNull()
        val rightNumber = right.toLongOrNull()
        val comparison = when {
            leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
            leftNumber != null -> -1
            rightNumber != null -> 1
            else -> left.compareTo(right)
        }
        if (comparison != 0) return comparison
    }
    return firstIdentifiers.size.compareTo(secondIdentifiers.size)
}

private data class ParsedVersion(val numbers: List<Long>, val preRelease: String?)

private fun parseVersion(version: String): ParsedVersion {
    val match = VERSION_PATTERN.matchEntire(version)
        ?: throw IllegalArgumentException("Formato de versión no válido: $version")
    val numbers = match.groupValues[1].split('.').map { component ->
        component.toLongOrNull()
            ?: throw IllegalArgumentException("Componente de versión fuera de rango: $version")
    }
    return ParsedVersion(numbers, match.groupValues[2].ifBlank { null })
}
