package android.net

class Network
class NetworkCapabilities {
    fun hasTransport(transport: Int): Boolean = transport == TRANSPORT_WIFI
    fun hasCapability(capability: Int): Boolean = true

    companion object {
        const val TRANSPORT_CELLULAR = 0
        const val TRANSPORT_WIFI = 1
        const val TRANSPORT_ETHERNET = 3
        const val NET_CAPABILITY_INTERNET = 12
        const val NET_CAPABILITY_NOT_METERED = 11
    }
}

open class ConnectivityManager {
    val activeNetwork: Network? get() = Network()
    fun getNetworkCapabilities(network: Network?): NetworkCapabilities? = NetworkCapabilities()
    val isActiveNetworkMetered: Boolean get() = false
}
