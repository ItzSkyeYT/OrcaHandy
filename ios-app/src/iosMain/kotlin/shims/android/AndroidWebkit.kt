// android.webkit stand-ins: the Bambu sign-in page is Android's (WebView); signing out clears nothing on iOS.
package android.webkit

class CookieManager private constructor() {
    fun removeAllCookies(@Suppress("UNUSED_PARAMETER") callback: ((Boolean) -> Unit)?) = Unit

    companion object {
        private val one = CookieManager()
        fun getInstance(): CookieManager = one
    }
}

class WebStorage private constructor() {
    fun deleteAllData() = Unit

    companion object {
        private val one = WebStorage()
        fun getInstance(): WebStorage = one
    }
}
