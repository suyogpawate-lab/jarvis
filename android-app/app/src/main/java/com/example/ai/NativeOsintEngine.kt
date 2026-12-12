package com.example.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Defensive, public-infrastructure OSINT only: DNS/RDAP for domains and public
 * IPs, plus public CVE metadata. It deliberately has no person/phone/username
 * lookup, credential discovery, or private-network scanning functions.
 */
class NativeOsintEngine {
    suspend fun investigate(target: String, type: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = target.trim().trimEnd('.')
            require(clean.isNotBlank() && clean.length <= 253) { "A valid target is required." }
            when (type.trim().lowercase(Locale.US)) {
                "domain" -> domainReport(clean)
                "ip" -> ipReport(clean)
                "software" -> softwareReport(clean)
                else -> error("Supported defensive OSINT target types are domain, ip, and software.")
            }
        }
    }

    private fun domainReport(domain: String): String {
        require(domain.matches(Regex("""(?i)^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}$"""))) {
            "Enter a public DNS domain name, not a URL, email address, or local hostname."
        }
        require(!domain.endsWith(".local", true) && !domain.equals("localhost", true)) {
            "Local hostnames are not supported by public OSINT."
        }
        val addresses = runCatching {
            InetAddress.getAllByName(domain).map { it.hostAddress }.distinct()
        }.getOrDefault(emptyList())
        val rdap = getJson("https://rdap.org/domain/${encode(domain)}")
        val events = rdap.optJSONArray("events")
        val eventLines = (0 until (events?.length() ?: 0)).mapNotNull { index ->
            val item = events?.optJSONObject(index) ?: return@mapNotNull null
            val action = item.optString("eventAction")
            val date = item.optString("eventDate")
            if (action.isBlank() || date.isBlank()) null else "- $action: $date"
        }.take(8)
        val nameservers = rdap.optJSONArray("nameservers")
        val nsLines = (0 until (nameservers?.length() ?: 0)).mapNotNull { index ->
            nameservers?.optJSONObject(index)?.optString("ldhName")?.takeIf { it.isNotBlank() }
        }.take(8)
        return buildString {
            appendLine("Defensive domain report: $domain")
            appendLine("DNS addresses: ${addresses.ifEmpty { listOf("No DNS answers returned") }.joinToString(", ")}")
            appendLine("RDAP name: ${rdap.optString("ldhName", domain)}")
            if (rdap.optString("handle").isNotBlank()) appendLine("Registry handle: ${rdap.optString("handle")}")
            if (nsLines.isNotEmpty()) appendLine("Nameservers: ${nsLines.joinToString(", ")}")
            if (eventLines.isNotEmpty()) appendLine("Registration events:\n${eventLines.joinToString("\n")}")
            append("Source: https://rdap.org/domain/${encode(domain)}")
        }
    }

    private fun ipReport(rawIp: String): String {
        val address = runCatching { InetAddress.getByName(rawIp) }.getOrElse {
            error("Enter a literal public IP address.")
        }
        require(rawIp.matches(Regex("""^[0-9a-fA-F:.]+$"""))) { "Enter a literal IP address, not a hostname." }
        require(!address.isAnyLocalAddress && !address.isLoopbackAddress &&
            !address.isLinkLocalAddress && !address.isSiteLocalAddress && !address.isMulticastAddress
        ) { "Private, local, link-local, and multicast IP addresses are not queried." }
        val rdap = getJson("https://rdap.org/ip/${encode(rawIp)}")
        return buildString {
            appendLine("Defensive public-IP report: ${address.hostAddress}")
            appendLine("RDAP name: ${rdap.optString("name", "Not supplied")}")
            appendLine("Network handle: ${rdap.optString("handle", "Not supplied")}")
            appendLine("Country: ${rdap.optString("country", "Not supplied")}")
            appendLine("Range: ${rdap.optString("startAddress")} – ${rdap.optString("endAddress")}")
            append("Source: https://rdap.org/ip/${encode(rawIp)}")
        }
    }

    private fun softwareReport(software: String): String {
        require(software.length in 2..120 && software.none { it == '\n' || it == '\r' }) {
            "Enter a software product or version (2–120 characters)."
        }
        val endpoint = "https://services.nvd.nist.gov/rest/json/cves/2.0?keywordSearch=${encode(software)}&resultsPerPage=8"
        val root = getJson(endpoint)
        val items = root.optJSONArray("vulnerabilities")
        val rows = (0 until (items?.length() ?: 0)).mapNotNull { index ->
            val cve = items?.optJSONObject(index)?.optJSONObject("cve") ?: return@mapNotNull null
            val id = cve.optString("id")
            val descriptions = cve.optJSONArray("descriptions")
            val description = (0 until (descriptions?.length() ?: 0)).mapNotNull { n ->
                descriptions?.optJSONObject(n)?.takeIf { it.optString("lang") == "en" }?.optString("value")
            }.firstOrNull().orEmpty()
            if (id.isBlank()) null else "- $id: ${description.take(260)}"
        }
        return buildString {
            appendLine("Public CVE search for: $software")
            appendLine("Matching records: ${root.optInt("totalResults", rows.size)}")
            if (rows.isEmpty()) appendLine("No matching CVE records were returned.")
            else append(rows.joinToString("\n"))
            append("\nSource: https://nvd.nist.gov/vuln/search")
        }
    }

    private fun getJson(rawUrl: String): JSONObject {
        val connection = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("Accept", "application/rdap+json, application/json")
            setRequestProperty("User-Agent", "JARVIS-Android/1.0")
        }
        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("Public registry returned HTTP $code.")
            JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")
}
