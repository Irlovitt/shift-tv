package com.irlovitt.shifttv

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.limelight.binding.crypto.AndroidCryptoProvider
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.PairingManager
import com.limelight.nvstream.mdns.MdnsComputer
import com.limelight.nvstream.mdns.MdnsDiscoveryListener
import com.limelight.nvstream.mdns.NsdManagerDiscoveryAgent
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/** A gaming PC running Sunshine that Shift has paired with. */
data class PcHost(val name: String, val address: String, val httpsPort: Int, val certB64: String) {
    val cert: X509Certificate
        get() = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(Base64.decode(certB64, Base64.NO_WRAP))) as X509Certificate
}

/** A game or app the PC offers for streaming. */
data class PcApp(val host: PcHost, val id: Int, val name: String, val hdr: Boolean)

/**
 * Streams games from a PC running Sunshine (or GeForce Experience), using Moonlight's engine.
 * Pairing, the game list and box art all happen inside Shift.
 */
object PcStream {
    /** Moonlight uses this fixed client ID; Sunshine tells clients apart by certificate. */
    const val UNIQUE_ID = "0123456789ABCDEF"

    fun crypto(context: Context) = AndroidCryptoProvider(context.applicationContext)

    private fun prefs(context: Context) = context.getSharedPreferences("shifttv", Context.MODE_PRIVATE)

    fun hosts(context: Context): List<PcHost> {
        val raw = prefs(context).getString("pc_hosts", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getJSONObject(it) }.map {
                PcHost(it.getString("name"), it.getString("address"), it.getInt("httpsPort"), it.getString("cert"))
            }
        }.getOrDefault(emptyList())
    }

    private fun save(context: Context, hosts: List<PcHost>) {
        val arr = JSONArray()
        hosts.forEach { arr.put(JSONObject().put("name", it.name).put("address", it.address).put("httpsPort", it.httpsPort).put("cert", it.certB64)) }
        prefs(context).edit().putString("pc_hosts", arr.toString()).apply()
    }

    fun forget(context: Context, host: PcHost) = save(context, hosts(context).filter { it.address != host.address })

    private fun http(context: Context, address: String, httpsPort: Int = 0, cert: X509Certificate? = null) =
        NvHTTP(ComputerDetails.AddressTuple(address, NvHTTP.DEFAULT_HTTP_PORT), httpsPort, UNIQUE_ID, cert, crypto(context))

    /** Finds PCs running Sunshine on the home network. Returns a stop function. */
    fun discover(context: Context, onFound: (name: String, address: String) -> Unit): () -> Unit {
        val agent = NsdManagerDiscoveryAgent(context, object : MdnsDiscoveryListener {
            override fun notifyComputerAdded(computer: MdnsComputer) {
                val addr = computer.localAddress?.hostAddress ?: return
                onFound(computer.name, addr)
            }
            override fun notifyDiscoveryFailure(e: Exception) {}
        })
        agent.startDiscovery(5_000)
        return { runCatching { agent.stopDiscovery() } }
    }

    /** A 4-digit PIN the viewer types into Sunshine on the PC. */
    fun newPin(): String = PairingManager.generatePinString()

    /**
     * Pairs with the PC. Blocks until the PIN is entered on the PC (or it gives up).
     * Returns null on success, or a message saying what went wrong. Call off the main thread.
     */
    fun pair(context: Context, name: String, address: String, pin: String): String? = runCatching {
        val http = http(context, address)
        val serverInfo = http.getServerInfo(true)
        val manager = http.pairingManager
        when (manager.pair(serverInfo, pin)) {
            PairingManager.PairState.PAIRED -> {
                val cert = manager.pairedCert ?: return@runCatching "The PC didn't send its certificate."
                val host = PcHost(
                    name = name.ifBlank { address },
                    address = address,
                    httpsPort = http.getHttpsPort(serverInfo),
                    certB64 = Base64.encodeToString(cert.encoded, Base64.NO_WRAP),
                )
                save(context, hosts(context).filter { it.address != address } + host)
                null
            }
            PairingManager.PairState.PIN_WRONG -> "The PIN didn't match. Try again."
            PairingManager.PairState.ALREADY_IN_PROGRESS -> "The PC is already pairing with another device. Try again in a minute."
            else -> "Pairing failed. Make sure Sunshine is running on the PC and try again."
        }
    }.getOrElse { "Couldn't reach the PC at $address: ${it.message ?: "no answer"}." }

    /** The games the PC offers. Call off the main thread. */
    fun apps(context: Context, host: PcHost): List<PcApp> =
        http(context, host.address, host.httpsPort, host.cert).appList.map { PcApp(host, it.appId, it.appName, it.isHdrSupported) }

    fun nvApp(app: PcApp) = NvApp(app.name, app.id, app.hdr)

    /** Ends the game running on the PC. Call off the main thread. */
    fun quit(context: Context, host: PcHost) = runCatching { http(context, host.address, host.httpsPort, host.cert).quitApp() }.getOrDefault(false)

    /** The PC's box art for a game, cached on the TV. Call off the main thread. */
    fun boxArt(context: Context, app: PcApp): ImageBitmap? {
        val dir = File(context.cacheDir, "pcart").apply { mkdirs() }
        val file = File(dir, "${app.host.address.replace(':', '_')}_${app.id}.png")
        if (!file.exists()) runCatching {
            http(context, app.host.address, app.host.httpsPort, app.host.cert).getBoxArt(nvApp(app)).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
        }
        if (!file.exists() || file.length() == 0L) return null
        return runCatching { BitmapFactory.decodeFile(file.path)?.asImageBitmap() }.getOrNull()
    }
}
