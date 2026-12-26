package ua.freenav.app.alerts

/**
 * Parses section 3 (CURRENT WARNING STATUS) of the public alerts.in.ua
 * situation report at https://alerts.in.ua/llm.
 *
 * Example lines:
 *   **Kyivska oblast (Київська область)** — air raid alert in effect since 12:35...
 *     3 areas affected: Vyshhorodskyi (Вишгородський), ... [yellow (drone level)].
 *   **Dnipropetrovska oblast (Дніпропетровська область)** — ... 5 areas affected:
 *     red (missile / mass-strike level): Synelnykivskyi (Синельниківський), ...;
 *     yellow (drone level): Nikopolskyi (Нікопольський), ....
 *   **Penzenska oblast (Пензенська область)** — ... Alert level: yellow (drone level).
 */
object SitrepParser {
    private const val SECTION_HEAD = "## 3. CURRENT WARNING STATUS"
    private val headerRe = Regex("^\\*\\*(.+?)\\*\\*\\s+[—–-]\\s+(.+)$")
    private val parenRe = Regex("\\(([^)]+)\\)")
    private val areaRe = Regex("([A-Za-zА-Яа-яЇїІіЄєҐґ][A-Za-zА-Яа-яЇїІіЄєҐґ0-9.'’ʼ\\- ]*?)\\s*\\(([^)]+)\\)")
    private const val RED_MARKER = "red (missile / mass-strike level):"
    private const val YELLOW_MARKER = "yellow (drone level):"
    private val CUTS = listOf(". The most recent", ". These ", ". This ", ". It ")

    fun parse(markdown: String): List<SitrepAlert> {
        val start = markdown.indexOf(SECTION_HEAD)
        if (start < 0) return emptyList()
        val after = markdown.substring(start + SECTION_HEAD.length)
        val end = after.indexOf("\n## ").let { if (it < 0) after.length else it }
        val section = after.substring(0, end)
        val out = ArrayList<SitrepAlert>()
        for (paragraph in section.split(Regex("\\n\\s*\\n"))) {
            val text = paragraph.trim()
            if (!text.startsWith("**")) continue
            if (text.startsWith("**Nominal") || text.startsWith("**Cross-border") || text.startsWith("**Poland")) continue
            val hm = headerRe.find(text) ?: continue
            val header = hm.groupValues[1]
            val body = hm.groupValues[2]
            val pm = parenRe.find(header) ?: continue
            val oblast = pm.groupValues[1].trim()
            val areasKey = "areas affected:"
            val idx = body.indexOf(areasKey)
            if (idx >= 0) {
                var listText = body.substring(idx + areasKey.length)
                for (cut in CUTS) {
                    val ci = listText.indexOf(cut)
                    if (ci >= 0) listText = listText.substring(0, ci)
                }
                listText = listText.trim().trimEnd('.')
                val defaultLevel = if (listText.contains("[yellow (drone level)]")) AlertLevel.AIR else AlertLevel.MISSILE
                val markers = ArrayList<Pair<Int, AlertLevel>>()
                var from = 0
                while (true) {
                    val ri = listText.indexOf(RED_MARKER, from)
                    val yi = listText.indexOf(YELLOW_MARKER, from)
                    val next = listOf(ri, yi).filter { it >= 0 }.minOrNull() ?: break
                    markers.add(next to if (next == ri) AlertLevel.MISSILE else AlertLevel.AIR)
                    from = next + 1
                }
                for (m in areaRe.findAll(listText)) {
                    val roman = m.groupValues[1].trim().lowercase()
                    if (roman == "red" || roman == "yellow") continue
                    val ukName = m.groupValues[2].trim()
                    if (ukName.isEmpty()) continue
                    val pos = m.range.first
                    val level = markers.lastOrNull { it.first < pos }?.second ?: defaultLevel
                    out.add(SitrepAlert(oblast, ukName, level, wholeOblast = false))
                }
            } else {
                if (body.contains("no alert", ignoreCase = true)) continue
                val level = when {
                    body.contains("Alert level: yellow") -> AlertLevel.AIR
                    body.contains("Alert level: red") -> AlertLevel.MISSILE
                    else -> AlertLevel.MISSILE
                }
                out.add(SitrepAlert(oblast, "", level, wholeOblast = true))
            }
        }
        return out
    }
}
