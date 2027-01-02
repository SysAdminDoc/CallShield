package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** What an emergency text says (#81). Wordings follow what RSCHS and MCHS send; the letters are [EmergencyAlertText.Danger]'s codes. */
class EmergencyAlertTextTest {
    /** "what starts|what ends", with a "?" when it calls off something it doesn't name. */
    private fun read(text: String): String {
        val message = EmergencyAlertText.parse(text)
        val starts =
            message
                ?.starts
                .orEmpty()
                .map { it.code }
                .sorted()
        val ends =
            message
                ?.ends
                .orEmpty()
                .map { it.code }
                .sorted()
        return starts.joinToString("") + "|" + ends.joinToString("") + if (message?.unclearEnd == true) "?" else ""
    }

    private fun check(vararg cases: Pair<String, String>) = cases.forEach { (text, want) -> assertEquals(text, want, read(text)) }

    @Test
    fun `each danger is told apart`() =
        check(
            "БЕСПИЛОТНАЯ ОПАСНОСТЬ в Курской области. Тел. 112" to "D|",
            "Внимание! Опасность атаки БПЛА (беспилотных воздушных судов / БВС) на территории Ростовской области. Тел. 112" to "D|",
            "Тревога в связи с угрозой непосредственного удара БПЛА. Зайдите в помещение, отойдите от окон... Тел. 112" to "S|",
            "Внимание жители Ейского района! Не покидайте здания, отойдите от окон, существует угроза поражения БПЛА. Тел. 112" to "S|",
            "РАКЕТНАЯ ОПАСНОСТЬ в Краснодарском крае. Тел. 112" to "M|",
            "АВИАЦИОННАЯ ОПАСНОСТЬ на территории Курской области. Тел. 112" to "A|",
            "Внимание всем! Воздушная тревога! Укройтесь в здании, отойдите от окон..." to "R|",
            "Ракетная и беспилотная опасность в Курской области" to "DM|",
            "Ракетная опасность! Это не учебная тревога" to "M|",
        )

    @Test
    fun `a cancel ends only the danger it names`() =
        check(
            "Отмена БЕСПИЛОТНОЙ ОПАСНОНОСТИ в Курской области. Тел. 112" to "|D",
            "Отмена угрозы БПЛА / АВИАЦИОННОЙ ОПАСНОСТИ на территории Курской обл. Тел. 112" to "|AD",
            "Отбой ракетной опасности в г. Ейск и беспилотной опасности. Тел. 112" to "|DM",
            "Отбой ракетной опасности, беспилотная опасность сохраняется" to "D|M",
            "Отбой опасности атаки БВС. Ракетная опасность сохраняется" to "M|D",
            "Ракетная опасность отменена" to "|M",
            "Снят режим беспилотной опасности" to "|D",
            "Отбой тревоги! Тел. 112" to "|?",
        )

    /** Reading these as a cancel would call off an alert that's still on. */
    @Test
    fun `a promised, denied or unrelated cancel ends nothing`() =
        check(
            "Отбой воздушной тревоги будет объявлен дополнительно" to "R|",
            "Отбой ракетной опасности не объявлен" to "M|",
            "Об отбое ракетной опасности сообщим дополнительно" to "M|",
            "Воздушная тревога! Оставайтесь в укрытии до отбоя воздушной тревоги" to "R|",
            "Занятия отменены из-за ракетной опасности" to "M|",
            "Воздушная тревога! Занятия в учебных заведениях отменены" to "R|",
        )

    @Test
    fun `advice, drills and weather aren't alerts`() =
        check(
            "При ракетной опасности спуститесь в укрытие. Тел. 112" to "|",
            "Завтра учебная воздушная тревога, сохраняйте спокойствие" to "|",
            "5 марта пройдет проверка систем оповещения, прозвучит сигнал Воздушная тревога" to "|",
            "Ожидается сильный ветер до 25 м/с. Тел. 112" to "|",
            "Отменена электричка. Тел. 112" to "|",
        )

    @Test
    fun `a place reads the same in every case ending`() {
        fun places(text: String) = EmergencyAlertText.parse(text)?.places

        val krasnodar = places("РАКЕТНАЯ ОПАСНОСТЬ в Краснодарском крае. Тел. 112")
        assertEquals(setOf("краснодар"), krasnodar?.regions)
        assertEquals(krasnodar, places("Отбой ракетной опасности на территории Краснодарского края"))
        assertEquals(setOf("крым"), places("Ракетная опасность в Республике Крым")?.regions)
        assertEquals(places("Ракетная опасность в г. Ейск"), places("Отбой ракетной опасности в городе Ейске"))
        val shebekino = places("Беспилотная опасность в Шебекинском городском округе Белгородской обл. Тел. 112")
        assertEquals(EmergencyAlertText.Places(setOf("белгород"), setOf("шебекин")), shebekino)
    }
}
