@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.irlovitt.shifttv

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Paid live TV services. Their channels only play inside their own apps (copy protection and
 * logins), so Shift finds the installed apps, opens them, and helps install the rest.
 */
object PaidTv {
    /** A service and words that identify its app by name. */
    data class Service(val name: String, val matches: List<String>, val note: String)

    val services = listOf(
        Service("YouTube TV", listOf("youtube tv"), "Over 100 channels, unlimited DVR"),
        Service("Sling TV", listOf("sling"), "Lower-cost channel packages"),
        Service("Hulu + Live TV", listOf("hulu"), "Live channels plus Hulu, Disney+ and ESPN+"),
        Service("Fubo", listOf("fubo"), "Sports-focused live TV"),
        Service("DIRECTV", listOf("directv"), "Cable-style lineup over the internet"),
        Service("Philo", listOf("philo"), "Entertainment channels, no sports or news"),
        Service("Frndly TV", listOf("frndly"), "Family and classic TV"),
        Service("Peacock", listOf("peacock"), "NBC channels and live sports"),
    )

    /** Installed apps that belong to a known live TV service, matched by app name. */
    fun installed(context: Context): List<Pair<Service, TvApp>> {
        val apps = InstalledApps.load(context)
        return services.mapNotNull { s ->
            apps.firstOrNull { a -> s.matches.any { a.label.contains(it, ignoreCase = true) } }?.let { s to it }
        }
    }

    /** Opens the Appstore so the viewer can get the service's app (its search links aren't reliable on every Fire TV). */
    fun getApp(context: Context, service: Service) {
        if (!InstalledApps.launch(context, "com.amazon.venezia")) openAppstoreSearch(context, service.name)
        Toast.makeText(context, "In the Appstore, search for ${service.name} and choose Get.", Toast.LENGTH_LONG).show()
    }
}

/** The "Live TV services" row: installed paid services, plus Add a service. */
@Composable
fun PaidTvRow() {
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    val installed by produceState(initialValue = emptyList<Pair<PaidTv.Service, TvApp>>()) {
        value = withContext(Dispatchers.IO) { runCatching { PaidTv.installed(context) }.getOrDefault(emptyList()) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp).height(1.dp).background(Color(0x33FFFFFF)))
        Text("Live TV services", style = MaterialTheme.typography.titleMedium, color = Color.White)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(start = 14.dp, top = 14.dp, bottom = 14.dp, end = 40.dp)) {
            items(installed, key = { it.first.name }) { (service, app) ->
                ServiceTile(service.name, app) { InstalledApps.launch(context, app.packageName) }
            }
            item(key = "add") { ServiceTile("+  Add a service", null) { adding = true } }
        }
        Text(
            if (installed.isEmpty()) "Have YouTube TV, Sling or another live TV subscription? Add its app and it shows up here. Their channels play in their own apps."
            else "These services play in their own apps.",
            color = QuietText, style = MaterialTheme.typography.labelMedium,
        )
    }
    if (adding) {
        val have = installed.map { it.first.name }.toSet()
        ShiftDialog(title = "Add a live TV service", onDismiss = { adding = false }, width = 620.dp) { focus ->
            Text("Paid services need their own app and subscription. Choose one to get its app.", color = QuietText)
            PaidTv.services.filter { it.name !in have }.forEachIndexed { i, s ->
                DialogButton("${s.name}  ·  ${s.note}", Modifier.focusRequesterIf(focus, i == 0)) { adding = false; PaidTv.getApp(context, s) }
            }
            DialogButton("Close") { adding = false }
        }
    }
}

@Composable
private fun ServiceTile(label: String, app: TvApp?, onClick: () -> Unit) {
    Surface(
        border = focusRing(RoundedCornerShape(8.dp)),
        glow = focusGlow(),
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f),
        colors = ClickableSurfaceDefaults.colors(containerColor = PanelColor, focusedContainerColor = PanelColor),
        modifier = Modifier.size(width = 200.dp, height = 112.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            val art = app?.art
            if (art != null) Image(art, contentDescription = label, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            else Text(label, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(10.dp))
        }
    }
}
