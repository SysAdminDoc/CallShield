package com.sysadmindoc.callshield.data

/** Splits one CSV line into trimmed cells; a quoted cell may hold commas and doubled quotes. */
internal object CsvLine {
    fun split(line: String): List<String> {
        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var index = 0
        while (index < line.length) {
            val char = line[index]
            when {
                char == '"' && inQuotes && index + 1 < line.length && line[index + 1] == '"' -> {
                    current.append('"')
                    index++
                }

                char == '"' -> {
                    inQuotes = !inQuotes
                }

                char == ',' && !inQuotes -> {
                    cells += current.toString().trim()
                    current.clear()
                }

                else -> {
                    current.append(char)
                }
            }
            index++
        }
        cells += current.toString().trim()
        return cells
    }
}
