package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.RuleEntity
import io.nekohasekai.sagernet.database.SagerDatabase
import org.json.JSONArray
import org.json.JSONObject

/**
 * Import Clash Meta / sing-box routing rules into the in-app Route list.
 * Subscriptions still parse outbounds only; this is the custom-rule path.
 */
object ClashRouteImporter {

    data class ParsedRule(
        val name: String,
        val domains: String = "",
        val ip: String = "",
        val port: String = "",
        val sourcePort: String = "",
        val source: String = "",
        val network: String = "",
        val protocol: String = "",
        val outboundName: String,
    )

    data class ImportResult(
        val rules: List<RuleEntity>,
        val skipped: List<String>,
        val unmappedOutbounds: List<String>,
    )

    private val clashLine = Regex(
        """^\s*-?\s*(DOMAIN-SUFFIX|DOMAIN-KEYWORD|DOMAIN-REGEX|DOMAIN|GEOSITE|GEOIP|IP-CIDR6|IP-CIDR|SRC-IP-CIDR|DST-PORT|SRC-PORT|NETWORK|PROTOCOL|MATCH)\s*,\s*(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    fun import(text: String): ImportResult {
        val skipped = mutableListOf<String>()
        val parsed = parse(text, skipped)
        val usable = parsed.filter { item ->
            val ok = item.domains.isNotBlank() || item.ip.isNotBlank() || item.port.isNotBlank() ||
                item.sourcePort.isNotBlank() || item.source.isNotBlank() ||
                item.network.isNotBlank() || item.protocol.isNotBlank()
            if (!ok) skipped += item.name
            ok
        }
        val unmapped = linkedSetOf<String>()
        val rules = usable.map { item ->
            val outbound = resolveOutbound(item.outboundName)
            if (outbound == 0L && !isCurrentProxyAlias(item.outboundName)) {
                unmapped += item.outboundName
            }
            RuleEntity(
                name = item.name,
                enabled = true,
                domains = item.domains,
                ip = item.ip,
                port = item.port,
                sourcePort = item.sourcePort,
                source = item.source,
                network = item.network,
                protocol = item.protocol,
                outbound = outbound,
            )
        }
        return ImportResult(rules, skipped, unmapped.toList())
    }

    fun parse(text: String, skipped: MutableList<String> = mutableListOf()): List<ParsedRule> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            parseSingBoxJson(trimmed, skipped)?.let { return it }
        }
        return parseClashText(trimmed, skipped)
    }

    private fun parseClashText(text: String, skipped: MutableList<String>): List<ParsedRule> {
        val rules = mutableListOf<ParsedRule>()
        var inRules = !text.contains(Regex("""(?m)^rules\s*:"""))
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.matches(Regex("""rules\s*:"""))) {
                inRules = true
                continue
            }
            if (!inRules) continue
            if (line.endsWith(":") && !line.startsWith("-") && !line.contains(",")) {
                // Next top-level YAML key (proxy-groups, dns, …)
                if (!line.startsWith("rules")) inRules = false
                continue
            }
            val parsed = parseClashLine(line)
            if (parsed != null) {
                rules += parsed
            } else if (line.startsWith("-") || clashLine.containsMatchIn(line)) {
                skipped += line.trimStart('-').trim()
            }
        }
        return rules
    }

    fun parseClashLine(raw: String): ParsedRule? {
        val line = raw.trim().removePrefix("-").trim()
        val match = clashLine.matchEntire(line) ?: return null
        val type = match.groupValues[1].uppercase()
        val rest = match.groupValues[2].trim()
        if (type == "MATCH") {
            val outbound = rest.split(",").first().trim().trim('"')
            return ParsedRule(name = "MATCH → $outbound", outboundName = outbound)
        }
        val parts = splitArgs(rest)
        if (parts.isEmpty()) return null
        val payload = parts[0].trim('"')
        val outbound = (parts.getOrNull(1) ?: "PROXY").trim().trim('"')
        if (payload.isEmpty() || outbound.isEmpty()) return null
        return when (type) {
            "DOMAIN" -> ParsedRule(
                name = "DOMAIN $payload",
                domains = "full:$payload",
                outboundName = outbound,
            )
            "DOMAIN-SUFFIX" -> ParsedRule(
                name = "SUFFIX $payload",
                domains = payload,
                outboundName = outbound,
            )
            "DOMAIN-KEYWORD" -> ParsedRule(
                name = "KEYWORD $payload",
                domains = "keyword:$payload",
                outboundName = outbound,
            )
            "DOMAIN-REGEX" -> ParsedRule(
                name = "REGEXP $payload",
                domains = "regexp:$payload",
                outboundName = outbound,
            )
            "GEOSITE" -> ParsedRule(
                name = "GEOSITE $payload",
                domains = "geosite:${payload.lowercase()}",
                outboundName = outbound,
            )
            "GEOIP" -> ParsedRule(
                name = "GEOIP $payload",
                ip = "geoip:${payload.lowercase()}",
                outboundName = outbound,
            )
            "IP-CIDR", "IP-CIDR6" -> ParsedRule(
                name = "$type $payload",
                ip = payload,
                outboundName = outbound,
            )
            "SRC-IP-CIDR" -> ParsedRule(
                name = "SRC $payload",
                source = payload,
                outboundName = outbound,
            )
            "DST-PORT" -> ParsedRule(
                name = "PORT $payload",
                port = payload.replace("/", ",").replace("-", ":"),
                outboundName = outbound,
            )
            "SRC-PORT" -> ParsedRule(
                name = "SRC-PORT $payload",
                sourcePort = payload.replace("/", ",").replace("-", ":"),
                outboundName = outbound,
            )
            "NETWORK" -> ParsedRule(
                name = "NETWORK $payload",
                network = payload.lowercase(),
                outboundName = outbound,
            )
            "PROTOCOL" -> ParsedRule(
                name = "PROTOCOL $payload",
                protocol = payload.lowercase(),
                outboundName = outbound,
            )
            else -> null
        }
    }

    private fun parseSingBoxJson(text: String, skipped: MutableList<String>): List<ParsedRule>? {
        return try {
            val root = when {
                text.startsWith("[") -> JSONObject().put("rules", JSONArray(text))
                else -> JSONObject(text)
            }
            val rules = when {
                root.has("rules") -> root.get("rules")
                root.optJSONObject("route")?.has("rules") == true ->
                    root.getJSONObject("route").get("rules")
                else -> return null
            }
            if (rules !is JSONArray) return null
            val out = mutableListOf<ParsedRule>()
            for (i in 0 until rules.length()) {
                val item = rules.optJSONObject(i)
                if (item == null) continue
                val parsed = parseSingBoxRule(item)
                if (parsed != null) out += parsed else skipped += item.toString()
            }
            out
        } catch (_: Exception) {
            null
        }
    }

    private fun parseSingBoxRule(obj: JSONObject): ParsedRule? {
        val outbound = obj.optString("outbound").ifBlank { "PROXY" }
        val domains = mutableListOf<String>()
        stringList(obj, "domain").forEach { domains += "full:$it" }
        stringList(obj, "domain_suffix").forEach { domains += it }
        stringList(obj, "domain_keyword").forEach { domains += "keyword:$it" }
        stringList(obj, "domain_regex").forEach { domains += "regexp:$it" }
        stringList(obj, "geosite").forEach { domains += "geosite:${it.lowercase()}" }
        val ips = mutableListOf<String>()
        stringList(obj, "ip_cidr").forEach { ips += it }
        stringList(obj, "geoip").forEach { ips += "geoip:${it.lowercase()}" }
        val port = (intOrStringList(obj, "port") + stringList(obj, "port_range")).joinToString("\n")
        val sourcePort =
            (intOrStringList(obj, "source_port") + stringList(obj, "source_port_range")).joinToString("\n")
        val source = stringList(obj, "source_ip_cidr").joinToString("\n")
        val network = stringList(obj, "network").joinToString(",")
        val protocol = stringList(obj, "protocol").joinToString(",")
        if (domains.isEmpty() && ips.isEmpty() && port.isBlank() && sourcePort.isBlank() &&
            source.isBlank() && network.isBlank() && protocol.isBlank()
        ) {
            return null
        }
        val label = (domains + ips + listOf(port, source).filter { it.isNotBlank() })
            .firstOrNull().orEmpty()
        return ParsedRule(
            name = label.ifBlank { outbound },
            domains = domains.joinToString("\n"),
            ip = ips.joinToString("\n"),
            port = port,
            sourcePort = sourcePort,
            source = source,
            network = network,
            protocol = protocol,
            outboundName = outbound,
        )
    }

    private fun stringList(obj: JSONObject, key: String): List<String> {
        if (!obj.has(key)) return emptyList()
        val value = obj.get(key)
        return when (value) {
            is JSONArray -> (0 until value.length()).map { value.get(it).toString() }
            else -> listOf(value.toString())
        }.map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun intOrStringList(obj: JSONObject, key: String): List<String> = stringList(obj, key)

    private fun splitArgs(rest: String): List<String> {
        // "payload,outbound,no-resolve" → ignore trailing flags
        val parts = rest.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        return parts.filterNot { it.equals("no-resolve", true) }
    }

    fun resolveOutbound(name: String): Long {
        val key = name.trim()
        if (key.isEmpty() || isCurrentProxyAlias(key)) return 0L
        if (isDirectAlias(key)) return -1L
        if (isBlockAlias(key)) return -2L
        val proxies = SagerDatabase.groupDao.allGroups()
            .flatMap { SagerDatabase.proxyDao.getByGroup(it.id) }
        val exact = proxies.firstOrNull { it.displayName().equals(key, ignoreCase = true) }
        if (exact != null) return exact.id
        return 0L
    }

    private fun isCurrentProxyAlias(name: String): Boolean {
        val n = name.trim()
        return n.equals("PROXY", true) || n.equals("GLOBAL", true) ||
            n.equals("auto", true) || n.equals("节点选择", true) ||
            n.equals("♻️ 自动选择", true) || n.equals("🚀 节点选择", true)
    }

    private fun isDirectAlias(name: String): Boolean {
        val n = name.trim()
        return n.equals("DIRECT", true) || n.equals("直连", true) ||
            n.equals("🎯 全球直连", true)
    }

    private fun isBlockAlias(name: String): Boolean {
        val n = name.trim()
        return n.equals("REJECT", true) || n.equals("REJECT-DROP", true) ||
            n.equals("BLOCK", true) || n.equals("拦截", true) ||
            n.equals("🛑 全球拦截", true)
    }
}
