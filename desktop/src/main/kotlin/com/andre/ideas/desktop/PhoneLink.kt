package com.andre.ideas.desktop

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The phone's canvases folder, as sync sees it. Paths are relative to `canvases/`. */
interface PhoneFiles {
    /** Every file, e.g. "<id>/canvas.json" and "<id>/images/<name>.jpg". */
    fun list(): List<String>
    fun read(path: String): ByteArray
    fun write(path: String, bytes: ByteArray)
    /** Deletes a file, or a folder with everything in it. */
    fun delete(path: String)

    /** Which phone tool these files belong to (its Tool Manager name). */
    val tool: String get() = PhoneLink.AUTHORITY
}

class PhoneException(message: String) : Exception(message)

/** Where the phone is and the key it accepts. */
@Serializable
data class PhoneConfig(val address: String, val key: String)

/**
 * Talks to LightOS's Tool Manager on the phone, which the phone serves over USB while Tool
 * Manager is open. Every request is signed with an HMAC of "METHOD\npath\ntimestamp" using a
 * key the phone knows (the same scheme Light's own Tool Manager page and Light Studio use).
 */
class PhoneLink(config: PhoneConfig) {
    val baseUrl: String = baseUrlFor(config.address)
        ?: throw PhoneException("\"${config.address}\" doesn't look like a phone address.")
    private val key = hexToBytes(config.key.trim())

    private val http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(4))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    private fun send(method: String, path: String, body: ByteArray? = null, timeoutSec: Long = 30): HttpResponse<ByteArray> {
        val ts = System.currentTimeMillis()
        val rawPath = path.substringBefore('?')
        val req = HttpRequest.newBuilder(URI.create(baseUrl + path))
            .timeout(Duration.ofSeconds(timeoutSec))
            .header("X-Tm-Timestamp", ts.toString())
            .header("X-Tm-Signature", sign("$method\n$rawPath\n$ts"))
            .method(
                method,
                if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofByteArray(body),
            )
            .apply { if (body != null) header("Content-Type", "application/octet-stream") }
            .build()
        val resp = try {
            http.send(req, HttpResponse.BodyHandlers.ofByteArray())
        } catch (e: java.net.ConnectException) {
            throw notReachable()
        } catch (e: java.net.http.HttpConnectTimeoutException) {
            throw notReachable()
        } catch (e: java.io.IOException) {
            throw if (e.message.orEmpty().contains("resolve", ignoreCase = true) || e.cause is java.net.UnknownHostException) notReachable()
            else PhoneException("Lost the phone partway: ${e.message ?: e.javaClass.simpleName}")
        }
        if (resp.statusCode() == 401 || resp.statusCode() == 403) {
            throw PhoneException("The phone turned down this computer's key. Pair again in Settings.")
        }
        if (resp.statusCode() !in 200..299) {
            throw PhoneException("The phone said ${resp.statusCode()}: ${String(resp.body()).take(200)}")
        }
        return resp
    }

    private fun notReachable() = PhoneException(
        "Can't reach the phone. Plug it in by USB and open Tool Manager on it, then try again.",
    )

    private fun sign(data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    /** Throws [PhoneException] if the phone can't be reached or won't accept the key. */
    fun check() {
        send("GET", "/api/validate", timeoutSec = 6)
    }

    /** The tool's canvases folder in Tool Manager, or a [PhoneException] saying what to do. */
    fun canvases(): PhoneFiles {
        val top = Json.parseToJsonElement(String(send("GET", "/api/tree/").body())).jsonArray
        val known = top.any { (it as? JsonObject)?.get("path")?.jsonPrimitive?.content == AUTHORITY }
        if (!known) {
            throw PhoneException(
                "The phone's Tool Manager doesn't list Bright Ideas yet. Make sure Bright Ideas 0.14.0 " +
                    "or later is installed, open it once on the phone, then try again.",
            )
        }
        return Folder("$AUTHORITY/$LEAF")
    }

    private inner class Folder(private val prefix: String) : PhoneFiles {
        override fun list(): List<String> {
            val out = ArrayList<String>()
            var page = 1
            while (true) {
                val resp = send("GET", "/api/files/${enc(prefix)}?flatten=true&size=200&page=$page&refresh=true")
                val obj = Json.parseToJsonElement(String(resp.body())).jsonObject
                for (e in obj["data"]?.jsonArray.orEmpty()) {
                    val o = e.jsonObject
                    if (o["type"]?.jsonPrimitive?.content == "Directory") continue
                    val p = o["path"]?.jsonPrimitive?.content ?: continue
                    out += p.removePrefix("$prefix/")
                }
                val more = obj["pagination"]?.jsonObject?.get("hasNext")?.jsonPrimitive?.boolean == true
                if (!more || page > 500) break
                page++
            }
            return out
        }

        override fun read(path: String): ByteArray = send("GET", "/api/data/${enc("$prefix/$path")}").body()

        override fun write(path: String, bytes: ByteArray) {
            send("POST", "/api/upload/${enc("$prefix/$path")}", bytes, timeoutSec = 120)
        }

        override fun delete(path: String) {
            send("DELETE", "/api/files/${enc("$prefix/$path")}")
        }
    }

    companion object {
        /** The phone tool's Tool Manager name: its id (`tool/lighttool.toml`) + ".lightfileprovider". */
        const val AUTHORITY = "com.andre.brightideas.lightfileprovider"
        /** The tool's name before v0.14.0, when its id was com.andre.ideas. */
        const val OLD_AUTHORITY = "com.andre.ideas.lightfileprovider"
        const val LEAF = "canvases"

        /** Each path segment percent-encoded (the signature covers the path as sent). */
        fun enc(path: String) = path.split('/').joinToString("/") {
            URLEncoder.encode(it, Charsets.UTF_8).replace("+", "%20")
        }

        /** Same rules as Light Studio: a USB name like lightphone-1234.local, a full URL, or a Wi-Fi IP. */
        fun baseUrlFor(address: String): String? {
            val a = address.trim()
            Regex("^(https?)://([^/#?]+)").find(a)?.let { return "${it.groupValues[1]}://${it.groupValues[2]}" }
            if (Regex("^\\d{1,3}([.-]\\d{1,3}){3}$").matches(a)) return "https://" + a.replace('.', '-') + ".my.local-ip.co:54449"
            if (Regex("^[A-Za-z0-9-]+\\.local$").matches(a)) return "http://$a:54448"
            return null
        }

        private fun hexToBytes(hex: String): ByteArray {
            require(hex.length % 2 == 0 && hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) { "The phone key isn't hex." }
            return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }

        /**
         * Trades the 6-digit code the phone shows for a key of this computer's own. Returns the
         * key, or throws [PhoneException].
         */
        fun pair(address: String, code: String): String {
            val base = baseUrlFor(address) ?: throw PhoneException("\"$address\" doesn't look like a phone address.")
            val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build()
            val req = HttpRequest.newBuilder(URI.create("$base/api/pair"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"code":"${code.filter(Char::isDigit)}"}"""))
                .build()
            val resp = try {
                http.send(req, HttpResponse.BodyHandlers.ofString())
            } catch (e: Exception) {
                throw PhoneException("Can't reach the phone. Plug it in by USB and open Tool Manager on it.")
            }
            if (resp.statusCode() != 200) throw PhoneException("The phone didn't accept that code. Try the one it shows now.")
            val key = (Json.parseToJsonElement(resp.body()) as? JsonObject)?.get("key")?.jsonPrimitive?.content
            return key ?: throw PhoneException("The phone answered oddly. Try again.")
        }
    }
}

/**
 * Finds how to reach the phone: a `.light-device` folder (Light Studio's: address.txt and
 * token.txt) in the folder the app was started from or any folder above it, or else a key this
 * app paired for itself (saved in %APPDATA%\Bright Ideas\phone.json).
 */
object PhoneSettings {
    private val file = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "Bright Ideas/phone.json")
    private val json = Json { ignoreUnknownKeys = true }

    /** The `.light-device` folder in use, if any. */
    fun lightDeviceFolder(): File? {
        System.getProperty("brightideas.device")?.let { File(it) }?.takeIf { isDeviceFolder(it) }?.let { return it }
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, ".light-device")
            if (isDeviceFolder(candidate)) return candidate
            dir = dir.parentFile
        }
        return null
    }

    private fun isDeviceFolder(f: File) = File(f, "address.txt").isFile && File(f, "token.txt").isFile

    fun load(): PhoneConfig? {
        lightDeviceFolder()?.let { d ->
            val address = File(d, "address.txt").readText().trim()
            val key = File(d, "token.txt").readText().trim()
            if (address.isNotEmpty() && key.isNotEmpty()) return PhoneConfig(address, key)
        }
        return runCatching { json.decodeFromString<PhoneConfig>(file.readText()) }.getOrNull()
    }

    /** Where the settings came from, for the Settings screen. */
    fun source(): String = lightDeviceFolder()?.let { "Light Studio's phone key (${it.path})" }
        ?: if (file.isFile) "a key this app paired for itself" else "not set up yet"

    fun savePaired(config: PhoneConfig) {
        file.parentFile.mkdirs()
        file.writeText(json.encodeToString(PhoneConfig.serializer(), config))
    }

    /** The saved address, for prefilling the pairing form. */
    fun lastAddress(): String? = load()?.address
}
