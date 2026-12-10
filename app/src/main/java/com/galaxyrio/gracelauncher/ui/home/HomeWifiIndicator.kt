package com.galaxyrio.gracelauncher.ui.home

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.em
import com.galaxyrio.gracelauncher.R

@DrawableRes
internal fun wifiDisconnectedIcon(wifiTransportPresentByNetwork: Iterable<Boolean>): Int? =
    if (wifiTransportPresentByNetwork.any { it }) null
    else R.drawable.home_wifi_disconnected

// The default network can be a VPN, so snapshot every network's Wi-Fi transport.
@Suppress("DEPRECATION")
private fun currentWifiTransportMatches(manager: ConnectivityManager): List<Boolean> =
    manager.allNetworks.map {
        manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

@Composable
internal fun rememberWifiDisconnectedIcon(): Int? {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(ConnectivityManager::class.java) }
    var icon by remember(manager) {
        mutableStateOf(wifiDisconnectedIcon(manager?.let(::currentWifiTransportMatches).orEmpty()))
    }
    DisposableEffect(context, manager) {
        if (manager == null) {
            onDispose { }
        } else {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            fun refresh() { icon = wifiDisconnectedIcon(currentWifiTransportMatches(manager)) }
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = refresh()
                override fun onLost(network: Network) = refresh()
                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = refresh()
            }
            manager.registerNetworkCallback(request, callback)
            refresh()
            onDispose { manager.unregisterNetworkCallback(callback) }
        }
    }
    return icon
}

@Composable
internal fun HomeWifiIndicator(
    @DrawableRes icon: Int,
    color: Color,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(R.string.home_wifi_disconnected)
    Box(modifier.testTag("home_wifi_indicator").clearAndSetSemantics { contentDescription = description }) {
        Text(
            text = buildAnnotatedString { appendInlineContent("wifi") },
            inlineContent = mapOf("wifi" to InlineTextContent(
                Placeholder(1.15.em, 1.15.em, PlaceholderVerticalAlign.TextCenter),
            ) { Icon(painterResource(icon), null, Modifier.fillMaxSize(), tint = color) }),
            style = textStyle,
            color = color,
            maxLines = 1,
        )
    }
}
