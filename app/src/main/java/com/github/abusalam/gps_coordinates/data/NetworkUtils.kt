package com.github.abusalam.gps_coordinates.data

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

sealed class InternetConnectionStatus {
    data object Available : InternetConnectionStatus()
    data class Unavailable(
        val reason: String,
        val isUnvalidated: Boolean = false
    ) : InternetConnectionStatus()
}

object NetworkUtils {

    @SuppressLint("MissingPermission")
    fun checkInternetConnection(context: Context): InternetConnectionStatus {
        return runCatching {
            val connectivityManager =
                context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return InternetConnectionStatus.Unavailable(
                        reason = "Unable to check network state. Please verify your internet connection and try again."
                    )

            val activeNetwork = connectivityManager.activeNetwork
                ?: return InternetConnectionStatus.Unavailable(
                    reason = "No active internet connection. Connect to Wi-Fi or mobile data and try again."
                )

            val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork)
                ?: return InternetConnectionStatus.Unavailable(
                    reason = "No active internet connection. Connect to Wi-Fi or mobile data and try again."
                )

            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return InternetConnectionStatus.Unavailable(
                    reason = "Current network does not provide internet access. Connect to Wi-Fi or mobile data and try again."
                )
            }

            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                return InternetConnectionStatus.Unavailable(
                    reason = "Connected network has no verified internet access. Check your connection and try again.",
                    isUnvalidated = true
                )
            }

            InternetConnectionStatus.Available
        }.getOrElse {
            InternetConnectionStatus.Unavailable(
                reason = "Unable to verify internet connection. Check your connection and try again."
            )
        }
    }

    fun isInternetAvailable(context: Context): Boolean {
        return checkInternetConnection(context) is InternetConnectionStatus.Available
    }
}
